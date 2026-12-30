package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.direct.cedar.CedarCallException;
import org.metadatacenter.cadsr.ingestor.direct.cedar.CedarClient;
import org.metadatacenter.cadsr.ingestor.direct.mapping.TemporalFields;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * An in-memory stand-in for the CEDAR resource server that follows the agreed value-constraint contract closely
 * enough to exercise the importer: drafts start at 0.0.1, publication needs the current entity tag and locks the
 * revision, a successor draft continues the version series, a binding resolves only to an existing published
 * revision with the exact version, and the server inserts the effective rules of a bound field itself.
 */
final class FakeCedar implements CedarClient {

  private static final JsonNodeFactory F = JsonNodeFactory.instance;
  static final String BASE = "https://repo.example.org/";
  static final Set<String> TEMPORAL = Set.of("xsd:date", "xsd:time", "xsd:dateTime");
  private static final Set<String> DATATYPES = Set.of("iri", "xsd:duration", "xsd:string", "xsd:decimal", "xsd:int", "xsd:long",
      "xsd:short", "xsd:byte", "xsd:float", "xsd:double", "xsd:date", "xsd:time", "xsd:dateTime");
  /** Inline rule keys that a bound field's YAML must not repeat beside its reference. */
  private static final Set<String> INLINE_RULE_KEYS = Set.of("datatype", "minLength", "maxLength", "regex",
      "minValue", "maxValue", "decimalPlaces", "unit", "values", "exclude", "actions", "temporalType",
      "durationType", "coarsestGranularity", "finestGranularity", "timezoneEnabled");
  private static final Map<String, String> INPUT_TYPES = Map.of("duration-field", "duration", "temporal-field", "temporal",
      "text-field", "textfield", "numeric-field", "numeric", "controlled-term-field", "textfield");

  private final Map<String, ObjectNode> constraints = new LinkedHashMap<>();
  private final Map<String, ObjectNode> fields = new LinkedHashMap<>();
  private final Map<String, String> folders = new HashMap<>();
  private final Map<String, Integer> etags = new HashMap<>();
  private final Map<String, List<String>> categoryLinks = new LinkedHashMap<>();
  private final List<String> operations = new ArrayList<>();
  private final Map<String, Integer> failures = new HashMap<>();
  private JsonNode categoryTree = F.objectNode();
  private int sequence;
  private int clock;

  private String tick() {
    return "2026-12-18T12:00:" + String.format("%02d", (++clock) % 60) + "." + clock + "Z";
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Test controls

  /** Makes the next call of the named operation fail as if the connection dropped. */
  FakeCedar failNext(String operation) {
    failures.merge(operation, 1, Integer::sum);
    return this;
  }

  FakeCedar categoryTree(JsonNode tree) {
    this.categoryTree = tree;
    return this;
  }

  synchronized List<String> operations() {
    return List.copyOf(operations);
  }

  synchronized long writes() {
    return operations.stream().filter(op -> !op.startsWith("get") && !op.startsWith("list")).count();
  }

  synchronized void clearOperations() {
    operations.clear();
  }

  synchronized void deleteArtifact(String id) {
    constraints.remove(id);
    fields.remove(id);
    folders.remove(id);
  }

  synchronized int constraintCount() {
    return constraints.size();
  }

  synchronized int fieldCount() {
    return fields.size();
  }

  ObjectNode constraint(String id) {
    return Checks.present(constraints.get(id), "the stored value constraint " + id);
  }

  ObjectNode field(String id) {
    return Checks.present(fields.get(id), "the stored field " + id);
  }

  Map<String, ObjectNode> fields() {
    return fields;
  }

  Map<String, ObjectNode> constraints() {
    return constraints;
  }

  List<String> categoriesOf(String id) {
    return categoryLinks.getOrDefault(id, List.of());
  }

  /** Seeds a field the legacy importer generated. */
  String seedLegacyField(String folder, String identifier, String version, String status, ObjectNode valueConstraints,
                         String instanceKey) {
    String id = BASE + "template-fields/legacy-" + (++sequence);
    ObjectNode body = F.objectNode();
    body.put("@id", id);
    body.put("@type", "https://schema.metadatacenter.org/core/TemplateField");
    body.put("schema:name", "Legacy field " + identifier);
    body.put("schema:description", "Legacy description");
    body.put("schema:identifier", identifier);
    body.put("pav:version", version);
    body.put("bibo:status", status);
    body.put("schema:schemaVersion", "1.6.0");
    body.put("skos:prefLabel", "Legacy question");
    body.set("_valueConstraints", valueConstraints);
    body.putObject("properties").putObject(instanceKey);
    fields.put(id, body);
    folders.put(id, folder);
    etags.put(id, 1);
    return id;
  }

  /** Seeds a field the legacy importer generated, with its presentation in {@code _ui}. */
  String seedLegacyField(String folder, String identifier, String version, String status, ObjectNode valueConstraints,
                         String instanceKey, ObjectNode ui) {
    String id = seedLegacyField(folder, identifier, version, status, valueConstraints, instanceKey);
    field(id).set("_ui", ui);
    return id;
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Reads

  @Override
  public synchronized List<String> listFolder(String folderId, String resourceType) throws CedarCallException {
    return listFolderItems(folderId, resourceType).stream().map(FolderItem::id).toList();
  }

  @Override
  public synchronized List<FolderItem> listFolderItems(String folderId, String resourceType) throws CedarCallException {
    track("list:" + resourceType);
    Map<String, ObjectNode> source = resourceType.equals("value-constraint") ? constraints : fields;
    List<FolderItem> items = new ArrayList<>();
    source.forEach((id, body) -> {
      if (folderId.equals(folders.get(id))) {
        items.add(new FolderItem(id, body.path("bibo:status").asText(null), body.path("pav:version").asText(null),
            body.path("pav:lastUpdatedOn").asText(null)));
      }
    });
    return items;
  }

  @Override
  public synchronized Versioned getValueConstraint(String id) throws CedarCallException {
    track("getConstraint");
    return versioned(require(constraints, id, "GET"));
  }

  @Override
  public synchronized Versioned getField(String id) throws CedarCallException {
    track("getField");
    return versioned(require(fields, id, "GET"));
  }

  @Override
  public synchronized JsonNode getCategoryTree() throws CedarCallException {
    track("getCategoryTree");
    return categoryTree;
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Value constraints

  @Override
  public synchronized Versioned createValueConstraint(String folderId, String yaml) throws CedarCallException {
    track("createConstraint");
    ObjectNode input = MiniYaml.parse(yaml);
    if (!"value-constraint".equals(input.path("type").asText())) {
      throw refuse("POST", 400, "wrong type");
    }
    String id = BASE + "value-constraints/" + (++sequence);
    ObjectNode body = F.objectNode();
    body.put("@id", id);
    body.put("@type", "https://schema.metadatacenter.org/core/ValueConstraint");
    body.put("schema:name", input.path("name").asText());
    body.put("schema:description", input.path("description").asText());
    body.put("schema:schemaVersion", "1.7.0");
    body.put("pav:version", "0.0.1");
    body.put("bibo:status", "bibo:draft");
    ObjectNode rules = body.putObject("_valueConstraints");
    input.fields().forEachRemaining(e -> {
      if (!Set.of("type", "name", "description").contains(e.getKey())) {
        rules.set(e.getKey(), e.getValue());
      }
    });
    if (!rules.has("datatype")) {
      throw refuse("POST", 400, "datatype is required");
    }
    String datatype = rules.get("datatype").asText();
    if (!DATATYPES.contains(datatype)) {
      // Datatypes are case-sensitive; xsd:Date or xsd:datetime is not a supported spelling.
      throw refuse("POST", 400, "unsupported datatype " + datatype);
    }
    if (TEMPORAL.contains(datatype) && rules.size() != 1) {
      String precision = rules.path("granularity").asText();
      boolean clock = !"xsd:date".equals(datatype) && !"day".equals(precision);
      if (!TemporalFields.allowsGranularity(datatype, precision)
          || rules.size() != (clock ? 3 : 2) || clock != rules.path("timezoneEnabled").isBoolean()) {
        throw refuse("POST", 400, "invalid temporal rules");
      }
    }
    if (rules.has("values") && rules.get("values").isEmpty()) {
      throw refuse("POST", 400, "empty positive set");
    }
    constraints.put(id, body);
    folders.put(id, folderId);
    etags.put(id, 1);
    return versioned(body);
  }

  @Override
  public synchronized Versioned replaceValueConstraint(String id, JsonNode body, @Nullable String etag)
      throws CedarCallException {
    track("replaceConstraint");
    ObjectNode stored = require(constraints, id, "PUT");
    checkWritable(id, stored, etag, "PUT");
    ObjectNode copy = (ObjectNode) body.deepCopy();
    copy.put("@id", id);
    copy.put("pav:version", stored.path("pav:version").asText());
    copy.put("bibo:status", "bibo:draft");
    copy.put("pav:lastUpdatedOn", tick());
    copy.set("pav:previousVersion", stored.get("pav:previousVersion"));
    constraints.put(id, copy);
    bump(id);
    return versioned(copy);
  }

  @Override
  public synchronized Versioned publishValueConstraint(String id, String newVersion, @Nullable String etag)
      throws CedarCallException {
    track("publishConstraint");
    ObjectNode stored = require(constraints, id, "PATCH");
    checkWritable(id, stored, etag, "PATCH");
    stored.put("bibo:status", "bibo:published");
    stored.put("pav:version", newVersion);
    stored.put("pav:lastUpdatedOn", tick());
    bump(id);
    return versioned(stored);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Fields

  @Override
  public synchronized Versioned createField(String folderId, String yaml) throws CedarCallException {
    track("createField");
    ObjectNode input = MiniYaml.parse(yaml);
    String type = input.path("type").asText();
    if (!INPUT_TYPES.containsKey(type)) {
      throw refuse("POST", 400, "unsupported field type " + type);
    }
    for (String retired : List.of("inputTimeZone", "temporalRules")) {
      if (input.has(retired)) {
        throw refuse("POST", 400, "unknown key " + retired);
      }
    }
    if (input.has("constraint")) {
      for (String key : INLINE_RULE_KEYS) {
        // A field bound to a legacy definition keeps its own precision, and with it its timezone setting.
        if (key.equals("timezoneEnabled") && input.has("granularity")) {
          continue;
        }
        if (input.has(key)) {
          throw refuse("POST", 400, "inline " + key + " beside a constraint reference");
        }
      }
      JsonNode reference = input.get("constraint");
      if (reference.size() != 2 || !reference.has("id") || !reference.has("version")) {
        throw refuse("POST", 400, "constraint needs exactly id and version");
      }
    }
    String id = BASE + "template-fields/" + (++sequence);
    ObjectNode body = F.objectNode();
    body.put("@id", id);
    body.put("@type", "https://schema.metadatacenter.org/core/TemplateField");
    body.put("schema:name", input.path("name").asText());
    body.put("schema:description", input.path("description").asText());
    body.put("pav:version", "0.0.1");
    body.put("bibo:status", "bibo:draft");
    body.put("schema:schemaVersion", "1.6.0");
    ObjectNode ui = body.putObject("_ui").put("inputType", INPUT_TYPES.get(type));
    if ("temporal-field".equals(type)) {
      copy(input, "granularity", ui, "temporalGranularity");
      if (input.has("inputTimeFormat")) ui.set("inputTimeFormat", input.get("inputTimeFormat"));
      if (input.has("timezoneEnabled")) ui.set("timezoneEnabled", input.get("timezoneEnabled"));
    }
    ObjectNode properties = body.putObject("properties");
    properties.putObject("controlled-term-field".equals(type) ? "@id" : "@value");
    ObjectNode local = F.objectNode().put("requiredValue", false).put("multipleChoice", false);
    body.set("_valueConstraints", local);
    if (input.has("constraint")) {
      body.set("_valueConstraintRef", input.get("constraint").deepCopy());
      project(body, "POST");
    }
    fields.put(id, body);
    folders.put(id, folderId);
    etags.put(id, 1);
    return versioned(body);
  }

  @Override
  public synchronized Versioned replaceField(String id, JsonNode body, @Nullable String etag) throws CedarCallException {
    track("replaceField");
    ObjectNode stored = require(fields, id, "PUT");
    checkWritable(id, stored, etag, "PUT");
    ObjectNode copy = (ObjectNode) body.deepCopy();
    if (stored.has("_valueConstraintRef") && !copy.has("_valueConstraintRef")) {
      throw refuse("PUT", 400, "silent detachment refused");
    }
    copy.put("@id", id);
    copy.put("pav:version", stored.path("pav:version").asText());
    copy.put("bibo:status", "bibo:draft");
    copy.put("pav:lastUpdatedOn", tick());
    copy.set("pav:previousVersion", stored.get("pav:previousVersion"));
    if (copy.has("_valueConstraintRef")) {
      project(copy, "PUT");
    }
    fields.put(id, copy);
    bump(id);
    return versioned(copy);
  }

  @Override
  public synchronized Versioned publishField(String id, String newVersion, @Nullable String etag) throws CedarCallException {
    track("publishField");
    ObjectNode stored = require(fields, id, "PATCH");
    checkWritable(id, stored, etag, "PATCH");
    stored.put("bibo:status", "bibo:published");
    stored.put("pav:version", newVersion);
    stored.put("pav:lastUpdatedOn", tick());
    bump(id);
    return versioned(stored);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Commands

  @Override
  public synchronized String createDraftSuccessor(String publishedId, String newVersion, String folderId)
      throws CedarCallException {
    track("createDraft");
    Map<String, ObjectNode> store = constraints.containsKey(publishedId) ? constraints : fields;
    ObjectNode source = require(store, publishedId, "POST");
    if (!"bibo:published".equals(source.path("bibo:status").asText())) {
      throw refuse("POST", 400, "draft of a draft");
    }
    for (ObjectNode other : store.values()) {
      if (publishedId.equals(other.path("pav:previousVersion").asText(null))) {
        throw refuse("POST", 400, "second successor");
      }
    }
    String id = BASE + (store == constraints ? "value-constraints/" : "template-fields/") + (++sequence);
    ObjectNode copy = source.deepCopy();
    copy.put("@id", id);
    copy.put("pav:version", newVersion);
    copy.put("bibo:status", "bibo:draft");
    copy.put("pav:previousVersion", publishedId);
    store.put(id, copy);
    folders.put(id, folderId);
    etags.put(id, 1);
    categoryLinks.put(id, new ArrayList<>(categoriesOf(publishedId)));
    return id;
  }

  @Override
  public synchronized void attachCategories(String artifactId, List<String> categoryIds) throws CedarCallException {
    track("attachCategories");
    categoryLinks.computeIfAbsent(artifactId, k -> new ArrayList<>()).addAll(categoryIds);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Contract helpers

  /** Resolves the binding of a field and inserts the projected rules next to its local flags. */
  private void project(ObjectNode field, String method) throws CedarCallException {
    String refId = field.path("_valueConstraintRef").path("id").asText(null);
    String refVersion = field.path("_valueConstraintRef").path("version").asText(null);
    ObjectNode definition = constraints.get(refId);
    if (definition == null || !"bibo:published".equals(definition.path("bibo:status").asText())
        || !definition.path("pav:version").asText().equals(refVersion)) {
      throw refuse(method, 400, "binding does not resolve to a published revision with that version");
    }
    JsonNode rules = definition.get("_valueConstraints");
    String datatype = rules.path("datatype").asText();
    // Field families: a temporal definition binds only to a temporal field, and no other definition does.
    boolean temporalField = "temporal".equals(field.path("_ui").path("inputType").asText(null));
    if ("xsd:duration".equals(datatype) != "duration".equals(field.at("/_ui/inputType").asText())
        || TEMPORAL.contains(datatype) != temporalField) {
      throw refuse(method, 400, "definition " + datatype + " cannot bind to input type "
          + field.path("_ui").path("inputType").asText(null));
    }
    ObjectNode local = F.objectNode();
    JsonNode current = field.get("_valueConstraints");
    for (String flag : List.of("requiredValue", "multipleChoice", "defaultValue")) {
      if (current != null && current.has(flag)) {
        local.set(flag, current.get(flag));
      }
    }
    if (TEMPORAL.contains(datatype)) {
      if (rules.has("granularity") == field.path("_ui").has("temporalGranularity")
          || (rules.has("granularity") && field.path("_ui").has("timezoneEnabled"))) {
        throw refuse(method, 400, "wrong temporal profile");
      }
      local.put("temporalType", datatype);
      copy(rules, "granularity", local, "temporalGranularity");
      copy(rules, "timezoneEnabled", local, "timezoneEnabled");
    } else switch (datatype) {
      case "xsd:duration" -> local.put("durationType", datatype);
      case "iri" -> {
        ArrayNode classes = local.putArray("classes");
        for (JsonNode value : rules.path("values")) {
          classes.addObject().put("uri", value.path("termIri").asText()).put("label", value.path("termLabel").asText())
              .put("type", "OntologyClass").put("source", value.path("sourceAcronym").asText());
        }
      }
      case "xsd:string" -> {
        copy(rules, "minLength", local, "minLength");
        copy(rules, "maxLength", local, "maxLength");
        copy(rules, "regex", local, "regex");
      }
      default -> {
        local.put("numberType", rules.path("datatype").asText());
        copy(rules, "minValue", local, "minValue");
        copy(rules, "maxValue", local, "maxValue");
        copy(rules, "decimalPlaces", local, "decimalPlace");
        copy(rules, "unit", local, "unitOfMeasure");
      }
    }
    // A submitted body can carry the effective rules it read earlier. They are accepted as a snapshot only when they
    // equal the projection; inline rules that contradict the binding are refused.
    for (String inline : List.of("classes", "valueSets", "minLength", "maxLength", "numberType", "minValue",
        "maxValue", "decimalPlace", "unitOfMeasure", "temporalType", "temporalGranularity", "timezoneEnabled",
        "durationType", "regex")) {
      if (current != null && current.has(inline) && !current.get(inline).equals(local.get(inline))) {
        throw refuse(method, 400, "inline rules contradict the binding");
      }
    }
    field.set("_valueConstraints", local);
    field.put("schema:schemaVersion", "1.7.0");
  }

  private static void copy(JsonNode from, String fromKey, ObjectNode to, String toKey) {
    if (from.has(fromKey)) {
      to.set(toKey, from.get(fromKey));
    }
  }

  private void checkWritable(String id, ObjectNode stored, @Nullable String etag, String method)
      throws CedarCallException {
    if ("bibo:published".equals(stored.path("bibo:status").asText())) {
      throw refuse(method, 400, "published revisions are immutable");
    }
    if (etag == null || !etag.equals(etagOf(id))) {
      throw refuse(method, 412, "stale or missing entity tag");
    }
  }

  private void track(String operation) throws CedarCallException {
    operations.add(operation);
    Integer pending = failures.get(operation);
    if (pending != null && pending > 0) {
      failures.put(operation, pending - 1);
      throw new CedarCallException("FAKE", operation, -1, "Simulated connection loss");
    }
  }

  private static ObjectNode require(Map<String, ObjectNode> store, String id, String method)
      throws CedarCallException {
    ObjectNode body = store.get(id);
    if (body == null) {
      throw new CedarCallException(method, String.valueOf(id), 404, "not found");
    }
    return body;
  }

  private static CedarCallException refuse(String method, int status, String message) {
    return new CedarCallException(method, "fake", status, message);
  }

  private void bump(String id) {
    etags.merge(id, 1, Integer::sum);
  }

  private String etagOf(String id) {
    return "\"" + id.hashCode() + "-" + etags.get(id) + "\"";
  }

  private Versioned versioned(ObjectNode body) {
    return new Versioned(body.deepCopy(), etagOf(body.path("@id").asText()));
  }
}
