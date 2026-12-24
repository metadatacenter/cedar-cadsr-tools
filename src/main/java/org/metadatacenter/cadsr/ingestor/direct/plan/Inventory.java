package org.metadatacenter.cadsr.ingestor.direct.plan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.direct.cedar.CedarCallException;
import org.metadatacenter.cadsr.ingestor.direct.cedar.CedarClient;
import org.metadatacenter.cadsr.ingestor.direct.mapping.Canonical;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * A read-only snapshot of the CEDAR state the plan depends on: the value constraints in the constraint folder, the
 * generated fields in the field folder, every artifact the ledger names, and the category tree. Loading it makes only
 * GET requests. An offline inventory is empty and marks the plan as not applicable.
 */
public final class Inventory {

  public static final String PUBLISHED = "bibo:published";
  public static final String DRAFT = "bibo:draft";

  /** A value constraint revision as CEDAR stores it. */
  public record ConstraintRecord(String id, @Nullable String name, @Nullable String version, @Nullable String status,
                                 @Nullable String previousVersion, String ruleDigest, JsonNode body) {
    public boolean published() {
      return PUBLISHED.equals(status);
    }
  }

  /** A field revision as CEDAR stores it. */
  public record FieldRecord(String id, @Nullable String identifier, @Nullable String version, @Nullable String status,
                            @Nullable String previousVersion, JsonNode body) {
    public boolean published() {
      return PUBLISHED.equals(status);
    }

    public @Nullable String boundId() {
      return body.path("_valueConstraintRef").path("id").asText(null);
    }

    public @Nullable String boundVersion() {
      return body.path("_valueConstraintRef").path("version").asText(null);
    }

    public @Nullable JsonNode effectiveRules() {
      return body.get("_valueConstraints");
    }
  }

  private final boolean live;
  private final Map<String, ConstraintRecord> constraints = new TreeMap<>();
  private final Map<String, FieldRecord> fields = new TreeMap<>();
  private record FieldKey(@Nullable String identifier, @Nullable String version) {}
  private final Map<FieldKey, List<FieldRecord>> byCde = new HashMap<>();
  private final Map<String, List<ConstraintRecord>> byDomain = new HashMap<>();
  private final Map<String, List<FieldRecord>> successors = new HashMap<>();
  private final Set<String> missing = new TreeSet<>();
  private final Map<String, Set<String>> categories = new TreeMap<>();
  private final Map<String, String> parentByCategoryId = new HashMap<>();
  private final Map<String, Boolean> attachableByCategoryId = new HashMap<>();
  private @Nullable String cadsrRootCategoryId;
  private final List<Finding> findings = new ArrayList<>();

  public record Destination(String server, String constraints, String fields) {
    public static Destination of(CedarClient client, String constraintFolderId, String fieldFolderId) {
      return new Destination(client.endpoint(), constraintFolderId, fieldFolderId);
    }
  }

  private @Nullable Destination destination;

  @Nullable Destination destination() {
    return destination;
  }

  private Inventory(boolean live) {
    this.live = live;
  }

  public static Inventory offline() {
    return new Inventory(false);
  }

  /** Builds an inventory from records already in memory. Intended for tests. */
  public static Inventory of(Collection<ConstraintRecord> constraintRecords, Collection<FieldRecord> fieldRecords,
                             Map<String, Set<String>> categoryMap) {
    Inventory inventory = new Inventory(true);
    constraintRecords.forEach(r -> inventory.constraints.put(r.id(), r));
    fieldRecords.forEach(r -> inventory.fields.put(r.id(), r));
    categoryMap.forEach((k, v) -> inventory.categories.put(k, new TreeSet<>(v)));
    inventory.indexArtifacts();
    return inventory;
  }

  public static Inventory load(CedarClient client, String constraintFolderId, String fieldFolderId, Ledger ledger)
      throws CedarCallException {
    return load(client, constraintFolderId, fieldFolderId, ledger, 1, InventoryCache.disabled());
  }

  public static Inventory load(CedarClient client, String constraintFolderId, String fieldFolderId, Ledger ledger,
                               int concurrency, InventoryCache cache) throws CedarCallException {
    if (concurrency < 1) {
      throw new IllegalArgumentException("Concurrency must be at least 1: " + concurrency);
    }
    Inventory inventory = new Inventory(true);
    inventory.destination = Destination.of(client, constraintFolderId, fieldFolderId);

    var constraintItems = indexListing(client.listFolderItems(constraintFolderId, "value-constraint"));
    Set<String> constraintIds = new LinkedHashSet<>(constraintItems.keySet());
    ledger.domains().forEach(d -> {
      String constraintId = d.constraintId();
      if (constraintId != null) {
        constraintIds.add(constraintId);
      }
    });
    List<String> constraintsToFetch = new ArrayList<>();
    for (String id : constraintIds) {
      JsonNode cached = cache.getPublished(InventoryCache.KIND_CONSTRAINT, constraintItems.get(id));
      if (cached != null) {
        inventory.addConstraint(cached);
      } else {
        constraintsToFetch.add(id);
      }
    }

    var fieldItems = indexListing(client.listFolderItems(fieldFolderId, "field"));
    Set<String> fieldIds = new LinkedHashSet<>(fieldItems.keySet());
    ledger.fields().forEach(f -> {
      String fieldId = f.fieldId();
      if (fieldId != null) {
        fieldIds.add(fieldId);
      }
      String predecessorId = f.predecessorId();
      if (predecessorId != null) {
        fieldIds.add(predecessorId);
      }
    });
    List<String> fieldsToFetch = new ArrayList<>();
    for (String id : fieldIds) {
      JsonNode cached = cache.getPublished(InventoryCache.KIND_FIELD, fieldItems.get(id));
      if (cached != null) {
        inventory.addField(cached);
      } else {
        fieldsToFetch.add(id);
      }
    }

    fetchBatch(constraintsToFetch, concurrency, id -> {
      try {
        var record = client.getValueConstraint(id).body();
        if (record == null || !id.equals(record.path("@id").textValue())) {
          throw new CedarCallException("GET", id, 200, "Missing or mismatched artifact identity");
        }
        cache.putIfPublished(InventoryCache.KIND_CONSTRAINT, record);
        synchronized (inventory) {
          inventory.addConstraint(record);
        }
      } catch (CedarCallException e) {
        if (e.status() == 404 && !constraintItems.containsKey(id)) {
          synchronized (inventory) {
            inventory.missing.add(id);
          }
        } else {
          throw e;
        }
      }
    });

    fetchBatch(fieldsToFetch, concurrency, id -> {
      try {
        var record = client.getField(id).body();
        if (record == null || !id.equals(record.path("@id").textValue())) {
          throw new CedarCallException("GET", id, 200, "Missing or mismatched artifact identity");
        }
        cache.putIfPublished(InventoryCache.KIND_FIELD, record);
        synchronized (inventory) {
          inventory.addField(record);
        }
      } catch (CedarCallException e) {
        if (e.status() == 404 && !fieldItems.containsKey(id)) {
          synchronized (inventory) {
            inventory.missing.add(id);
          }
        } else {
          throw e;
        }
      }
    });

    JsonNode tree = client.getCategoryTree();
    if (tree != null) {
      inventory.indexCategories(tree);
    } else {
      inventory.findings.add(Finding.warning("category-tree-unavailable", "inventory",
          "The deployment returned no category tree. New fields will not be attached to categories."));
    }
    inventory.indexArtifacts();
    return inventory;
  }

  private static Map<String, CedarClient.FolderItem> indexListing(List<CedarClient.FolderItem> items) {
    Map<String, CedarClient.FolderItem> map = new LinkedHashMap<>(items.size());
    for (CedarClient.FolderItem item : items) {
      map.put(item.id(), item);
    }
    return map;
  }

  @FunctionalInterface
  private interface FetchTask {
    void run(String id) throws CedarCallException;
  }

  private static void fetchBatch(List<String> ids, int concurrency, FetchTask task) throws CedarCallException {
    if (ids.isEmpty()) {
      return;
    }
    if (concurrency <= 1 || ids.size() == 1) {
      for (String id : ids) {
        task.run(id);
      }
      return;
    }
    int workers = Math.min(concurrency, ids.size());
    ExecutorService pool = Executors.newFixedThreadPool(workers, runnable -> {
      Thread t = new Thread(runnable, "cadsr-inventory");
      t.setDaemon(true);
      return t;
    });
    try {
      List<Future<Void>> futures = new ArrayList<>(ids.size());
      for (String id : ids) {
        futures.add(pool.submit(() -> {
          task.run(id);
          return null;
        }));
      }
      for (Future<Void> future : futures) {
        try {
          future.get();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          futures.forEach(f -> f.cancel(true));
          throw new CedarCallException("GET", "inventory", -1, "Interrupted while loading inventory");
        } catch (ExecutionException e) {
          futures.forEach(f -> f.cancel(true));
          Throwable cause = e.getCause();
          if (cause instanceof CedarCallException call) {
            throw call;
          }
          if (cause instanceof RuntimeException runtime) {
            throw runtime;
          }
          if (cause instanceof Error error) {
            throw error;
          }
          throw new RuntimeException(cause);
        }
      }
    } finally {
      pool.shutdownNow();
    }
  }

  void addConstraint(JsonNode body) {
    String id = body.path("@id").asText(null);
    if (id == null) {
      return;
    }
    constraints.put(id, new ConstraintRecord(id, body.path("schema:name").asText(null),
        body.path("pav:version").asText(null), body.path("bibo:status").asText(null),
        text(body, "pav:previousVersion"), Canonical.ruleDigest(body.path("_valueConstraints")), body));
  }

  void addField(JsonNode body) {
    String id = body.path("@id").asText(null);
    if (id == null) {
      return;
    }
    fields.put(id, new FieldRecord(id, text(body, "schema:identifier"), body.path("pav:version").asText(null),
        body.path("bibo:status").asText(null), text(body, "pav:previousVersion"), body));
  }

  /**
   * Indexes the category tree by caDSR category identifier. A caDSR classification can appear at more than one depth
   * of the tree, so one identifier can resolve to several CEDAR categories, as in the legacy tool.
   */
  void indexCategories(JsonNode node) {
    indexCategories(node, null);
  }

  private void indexCategories(JsonNode node, @Nullable String parentId) {
    String cedarId = node.hasNonNull("@id") ? node.get("@id").asText() : null;
    if (cedarId != null) {
      if (parentId != null) {
        parentByCategoryId.put(cedarId, parentId);
      }
      boolean attachable = !node.has("attachable") || node.get("attachable").asBoolean(true);
      attachableByCategoryId.put(cedarId, attachable);
    }
    if (cedarId != null && node.hasNonNull("schema:identifier")) {
      String uniqueId = node.get("schema:identifier").asText();
      if (org.metadatacenter.cadsr.ingestor.util.Constants.CADSR_CATEGORY_SCHEMA_ORG_ID.equals(uniqueId)) {
        cadsrRootCategoryId = cedarId;
      }
      String[] parts = uniqueId.split("/");
      String cadsrId = parts.length <= 4 ? uniqueId
          : parts[0] + "/" + parts[1] + "/" + parts[2] + "/" + parts[parts.length - 1];
      categories.computeIfAbsent(cadsrId, k -> new TreeSet<>()).add(cedarId);
    }
    for (JsonNode child : node.path("children")) {
      indexCategories(child, cedarId);
    }
  }

  public boolean live() {
    return live;
  }

  public @Nullable ConstraintRecord constraint(@Nullable String id) {
    return id == null ? null : constraints.get(id);
  }

  public @Nullable FieldRecord field(@Nullable String id) {
    return id == null ? null : fields.get(id);
  }

  public boolean isMissing(String id) {
    return missing.contains(id);
  }

  public Collection<FieldRecord> fields() {
    return fields.values();
  }

  public List<Finding> findings() {
    return List.copyOf(findings);
  }

  // Build once in sorted identity order. Scanning the entire catalog for each CDE is quadratic.
  private void indexArtifacts() {
    for (ConstraintRecord record : constraints.values()) {
      String name = record.name();
      if (name == null || !name.endsWith(")")) continue;
      int start = name.lastIndexOf('(');
      if (start >= 0) {
        String suffix = name.substring(start + 1, name.length() - 1);
        byDomain.computeIfAbsent(suffix, ignored -> new ArrayList<>()).add(record);
      }
    }
    for (FieldRecord record : fields.values()) {
      FieldKey key = new FieldKey(record.identifier(), record.version());
      byCde.computeIfAbsent(key, ignored -> new ArrayList<>()).add(record);
      String previousVersion = record.previousVersion();
      if (previousVersion != null) {
        successors.computeIfAbsent(previousVersion, ignored -> new ArrayList<>()).add(record);
      }
    }
  }

  public List<ConstraintRecord> constraintsNamedFor(DomainKey key) {
    return List.copyOf(byDomain.getOrDefault(key.asString(), List.of()));
  }

  public List<FieldRecord> fieldsFor(String cdePublicId, String fieldVersion) {
    return List.copyOf(byCde.getOrDefault(new FieldKey(cdePublicId, fieldVersion), List.of()));
  }

  /** Follow a single chain. A fork or cycle gives no safe revision to update. */
  public FieldRecord head(FieldRecord start) {
    FieldRecord current = start;
    Set<String> seen = new LinkedHashSet<>();
    while (seen.add(current.id())) {
      List<FieldRecord> next = successors.get(current.id());
      if (next == null) return current;
      if (next.size() != 1) throw new IllegalArgumentException("Multiple field successors for " + current.id());
      current = next.get(0);
    }
    throw new IllegalArgumentException("Cyclic field revisions for " + start.id());
  }

  /** The CEDAR categories a caDSR category identifier resolves to; empty when the tree does not contain it. */
  public Set<String> categoriesFor(String cadsrCategoryId) {
    return categories.getOrDefault(cadsrCategoryId, Set.of());
  }

  /** The CEDAR @id of the NCI caDSR category, used for caDSR CDEs with no sub-classification. */
  public @Nullable String cadsrRootCategoryId() {
    return cadsrRootCategoryId;
  }

  /**
   * Filters to attachable categories and drops any category that is an ancestor of another category
   * in the same set, so imported CDEs never carry both a category and one of its subcategories.
   */
  public List<String> collapseToMostSpecific(Collection<String> candidateIds) {
    Set<String> attachable = new TreeSet<>();
    for (String id : candidateIds) {
      if (attachableByCategoryId.getOrDefault(id, true)) {
        attachable.add(id);
      }
    }
    Set<String> redundantAncestors = new HashSet<>();
    for (String id : attachable) {
      String ancestor = parentByCategoryId.get(id);
      Set<String> visited = new HashSet<>();
      while (ancestor != null && visited.add(ancestor)) {
        if (attachable.contains(ancestor)) {
          redundantAncestors.add(ancestor);
        }
        ancestor = parentByCategoryId.get(ancestor);
      }
    }
    attachable.removeAll(redundantAncestors);
    return new ArrayList<>(attachable);
  }

  /**
   * A digest of everything in the inventory that can change a plan. Two plans computed from the same sources,
   * options, ledger and inventory digest are identical.
   */
  public String digest() {
    if (!live) {
      return "offline";
    }
    JsonNodeFactory f = JsonNodeFactory.instance;
    ObjectNode root = f.objectNode();
    ArrayNode c = root.putArray("constraints");
    constraints.values().forEach(r -> c.addObject().put("id", r.id()).put("name", r.name())
        .put("version", r.version()).put("status", r.status()).put("previousVersion", r.previousVersion())
        .put("ruleDigest", r.ruleDigest()));
    ArrayNode fl = root.putArray("fields");
    fields.values().forEach(r -> {
      ObjectNode n = fl.addObject().put("id", r.id()).put("identifier", r.identifier()).put("version", r.version())
          .put("status", r.status()).put("previousVersion", r.previousVersion())
          .put("boundId", r.boundId()).put("boundVersion", r.boundVersion());
      JsonNode effectiveRules = r.effectiveRules();
      n.set("rules", effectiveRules == null ? f.nullNode() : Canonical.sorted(effectiveRules));
      // The planner reads the input type and temporal granularity to decide whether a field can be rebound.
      JsonNode ui = r.body().get("_ui");
      if (ui != null && ui.isObject()) {
        ObjectNode presentation = f.objectNode();
        for (String key : List.of("inputType", "temporalGranularity")) {
          if (ui.has(key)) {
            presentation.set(key, ui.get(key));
          }
        }
        if (presentation.size() > 0) {
          n.set("ui", Canonical.sorted(presentation));
        }
      }
      JsonNode properties = r.body().path("properties");
      n.set("properties", properties.isMissingNode() ? f.nullNode()
          : Canonical.sorted(f.textNode(String.join(",", fieldNames(properties)))));
    });
    ArrayNode m = root.putArray("missing");
    missing.forEach(m::add);
    ObjectNode cat = root.putObject("categories");
    categories.forEach((k, v) -> {
      ArrayNode ids = cat.putArray(k);
      v.forEach(ids::add);
    });
    return "sha256:" + Canonical.sha256(Canonical.text(root));
  }

  private static List<String> fieldNames(JsonNode node) {
    List<String> names = new ArrayList<>();
    node.fieldNames().forEachRemaining(names::add);
    names.sort(String::compareTo);
    return names;
  }

  private static @Nullable String text(JsonNode node, String name) {
    JsonNode value = node.get(name);
    return value == null || value.isNull() ? null : value.asText();
  }
}
