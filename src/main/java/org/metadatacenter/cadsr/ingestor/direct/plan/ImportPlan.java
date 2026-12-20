package org.metadatacenter.cadsr.ingestor.direct.plan;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.direct.mapping.Canonical;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.model.CodedEntry;
import org.metadatacenter.cadsr.ingestor.direct.model.ConstraintKind;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Every action an import would take, derived only from the sources, the options, the ledger and the inventory. The
 * plan contains no timestamps and no local paths, so the same inputs always produce the same plan and the same
 * digest. An apply run recomputes the plan and refuses to write unless its digest equals the one the operator
 * reviewed in the dry run.
 */
public final class ImportPlan {

  public static final String FORMAT = "cadsr-direct-plan/1";

  /** What happens to a definition. */
  public enum DomainAction {
    /** The exact published revision already exists. No write. */
    REUSE,
    /** A draft with the same rules exists from an interrupted run. Publish it. */
    PUBLISH_DRAFT,
    /** Create a new definition series and publish its first revision. */
    CREATE,
    /** Create the successor draft of the series head, replace its rules and publish it. */
    REVISE,
    /** Nothing is published, because the domain is unsupported, conflicting or blocked. */
    NONE
  }

  /** The state of a domain key after comparing all its records with the ledger and the inventory. */
  public enum DomainState { MAPPED, UNSUPPORTED, CONFLICT, BLOCKED }

  /** What happens to the field of a CDE. */
  public enum FieldAction {
    /** Create a new bound field, complete its metadata, publish it and attach its categories. */
    CREATE_BOUND,
    /** Bind an existing draft field in place, then publish it. */
    UPDATE_DRAFT,
    /** Create the successor draft of an existing published field, bind it and publish it. */
    SUCCESSOR_AND_BIND,
    /** The field head is a bound draft from an interrupted run. Publish it. */
    PUBLISH_BOUND_DRAFT,
    /** The field head is already bound to the exact target revision. No write. */
    ALREADY_BOUND,
    /** An existing field is left unchanged, with a reason. */
    RETAIN,
    /** No field exists and none is created, with a reason. */
    UNCONVERTED
  }

  /** The plan for one domain key. */
  public static final class DomainPlan {
    public DomainKey key;
    public DomainState state;
    public DomainAction action = DomainAction.NONE;
    public DomainMapping mapping;
    public @Nullable String targetId;
    public @Nullable String targetVersion;
    public @Nullable String draftId;
    public @Nullable String predecessorId;
    public @Nullable String predecessorVersion;
    public @Nullable DomainKey predecessorKey;
    public @Nullable String newVersion;
    public boolean recovered;
    public @Nullable String reasonCode;
    public @Nullable String reasonDetail;
    public final List<String> usedBy = new ArrayList<>();
    public final List<String> sourceRefs = new ArrayList<>();

    public DomainPlan(DomainKey key, DomainMapping mapping) {
      this.key = Objects.requireNonNull(key, "key");
      this.mapping = Objects.requireNonNull(mapping, "mapping");
      this.state = mapping.isMapped() ? DomainState.MAPPED : DomainState.UNSUPPORTED;
    }

    public boolean usable() {
      return state == DomainState.MAPPED && action != DomainAction.NONE;
    }

    ObjectNode toJson() {
      ObjectNode n = JsonNodeFactory.instance.objectNode();
      ConstraintKind kind = mapping.kind();
      DomainKey predKey = predecessorKey;
      ObjectNode rules = mapping.rules();
      ObjectNode source = mapping.source();
      n.put("action", action.name());
      n.put("description", mapping.description());
      n.put("draftId", draftId);
      n.put("key", key.asString());
      n.put("kind", kind == null ? null : kind.name());
      n.put("name", mapping.name());
      n.put("newVersion", newVersion);
      n.put("predecessorId", predecessorId);
      n.put("predecessorKey", predKey == null ? null : predKey.asString());
      n.put("predecessorVersion", predecessorVersion);
      n.put("publicId", key.publicId());
      n.put("reasonCode", reasonCode);
      n.put("reasonDetail", reasonDetail);
      n.put("recovered", recovered);
      n.put("ruleDigest", mapping.ruleDigest());
      n.set("rules", rules == null ? null : rules.deepCopy());
      if (source != null) {
        // Keep the source evidence in the plan digest, outside the published rule body.
        n.set("source", source.deepCopy());
      }
      n.put("state", state.name());
      n.put("targetId", targetId);
      n.put("targetVersion", targetVersion);
      ArrayNode uses = n.putArray("usedBy");
      usedBy.forEach(uses::add);
      n.put("version", key.version());
      return n;
    }
  }

  /** The plan for one CDE key. */
  public static final class FieldPlan {
    public String cdePublicId;
    public String cdeVersion;
    public @Nullable DomainKey domainKey;
    public FieldAction action;
    public @Nullable String fieldType;
    /**
     * The field-local {@code _ui} keys a temporal field receives when the importer creates it, or null. An existing
     * field keeps its own presentation.
     */
    public @Nullable ObjectNode fieldUi;
    public @Nullable String name;
    public @Nullable String description;
    public @Nullable String preferredQuestion;
    public List<String> alternateQuestions = List.of();
    public List<String> cadsrCategoryIds = List.of();
    public List<String> cedarCategoryIds = List.of();
    public @Nullable String publishVersion;
    public @Nullable String existingId;
    public @Nullable String existingVersion;
    public @Nullable String existingStatus;
    public @Nullable String comparison;
    public @Nullable String reasonCode;
    public @Nullable String reasonDetail;

    public FieldPlan(String cdePublicId, String cdeVersion, FieldAction action) {
      this.cdePublicId = Objects.requireNonNull(cdePublicId, "cdePublicId");
      this.cdeVersion = Objects.requireNonNull(cdeVersion, "cdeVersion");
      this.action = Objects.requireNonNull(action, "action");
    }

    public String cdeKey() {
      return cdePublicId + "v" + cdeVersion;
    }

    public boolean writes() {
      return action == FieldAction.CREATE_BOUND || action == FieldAction.UPDATE_DRAFT
          || action == FieldAction.SUCCESSOR_AND_BIND || action == FieldAction.PUBLISH_BOUND_DRAFT;
    }

    ObjectNode toJson() {
      ObjectNode n = JsonNodeFactory.instance.objectNode();
      DomainKey dk = domainKey;
      ObjectNode ui = fieldUi;
      n.put("action", action.name());
      ArrayNode alternates = n.putArray("alternateQuestions");
      alternateQuestions.forEach(alternates::add);
      ArrayNode cadsr = n.putArray("cadsrCategoryIds");
      cadsrCategoryIds.forEach(cadsr::add);
      ArrayNode cedar = n.putArray("cedarCategoryIds");
      cedarCategoryIds.forEach(cedar::add);
      n.put("cdePublicId", cdePublicId);
      n.put("cdeVersion", cdeVersion);
      n.put("comparison", comparison);
      n.put("description", description);
      n.put("domainKey", dk == null ? null : dk.asString());
      n.put("existingId", existingId);
      n.put("existingStatus", existingStatus);
      n.put("existingVersion", existingVersion);
      n.put("fieldType", fieldType);
      if (ui != null) {
        n.set("fieldUi", ui.deepCopy());
      }
      n.put("name", name);
      n.put("preferredQuestion", preferredQuestion);
      n.put("publishVersion", publishVersion);
      n.put("reasonCode", reasonCode);
      n.put("reasonDetail", reasonDetail);
      return n;
    }
  }

  public final ImportOptions options;
  public final List<CadsrXmlReader.SourceFile> files;
  public final boolean liveInventory;
  public final Inventory.@Nullable Destination destination;
  public final String inventoryDigest;
  public final String ledgerDigest;
  private record CdeKey(String publicId, String version) {}
  private final Map<DomainKey, DomainPlan> byDomain = new HashMap<>();
  private final Map<CdeKey, FieldPlan> byCde = new HashMap<>();
  public final List<DomainPlan> domains;
  public final List<FieldPlan> fields;
  public final List<ObjectNode> retirementCandidates;
  public final List<Finding> findings;
  public final ObjectNode statistics;

  ImportPlan(ImportOptions options, List<CadsrXmlReader.SourceFile> files, boolean liveInventory,
             Inventory.@Nullable Destination destination, String inventoryDigest, String ledgerDigest, List<DomainPlan> domains, List<FieldPlan> fields,
             List<ObjectNode> retirementCandidates, List<Finding> findings, ObjectNode statistics) {
    this.options = options;
    this.files = List.copyOf(files);
    this.liveInventory = liveInventory;
    this.destination = destination;
    this.inventoryDigest = inventoryDigest;
    this.ledgerDigest = ledgerDigest;
    this.domains = List.copyOf(domains);
    this.fields = List.copyOf(fields);
    domains.forEach(domain -> byDomain.put(domain.key, domain));
    fields.forEach(field -> byCde.put(new CdeKey(field.cdePublicId, field.cdeVersion), field));
    this.retirementCandidates = List.copyOf(retirementCandidates);
    this.findings = List.copyOf(findings);
    this.statistics = statistics;
  }

  public @Nullable DomainPlan domain(@Nullable DomainKey key) {
    return key == null ? null : byDomain.get(key);
  }

  public @Nullable FieldPlan field(String publicId, String version) {
    return byCde.get(new CdeKey(publicId, version));
  }

  /** The number of CEDAR writes the plan would make, counted by action. Zero means the catalog is reconciled. */
  public int pendingWrites() {
    int writes = 0;
    for (DomainPlan d : domains) {
      if (d.action == DomainAction.CREATE || d.action == DomainAction.REVISE || d.action == DomainAction.PUBLISH_DRAFT) {
        writes++;
      }
    }
    for (FieldPlan f : fields) {
      if (f.writes()) {
        writes++;
      }
    }
    return writes;
  }

  /** The plan without its digest. The digest covers exactly this content. */
  public ObjectNode body() {
    JsonNodeFactory f = JsonNodeFactory.instance;
    ObjectNode root = f.objectNode();
    root.put("format", FORMAT);
    ArrayNode d = root.putArray("domains");
    domains.forEach(plan -> d.add(plan.toJson()));
    ArrayNode fl = root.putArray("fields");
    fields.forEach(plan -> fl.add(plan.toJson()));
    ArrayNode inputs = root.putArray("inputs");
    files.forEach(file -> inputs.addObject().put("name", file.name()).put("records", file.records())
        .put("replacedCharacters", file.replacedCharacters()).put("sha256", file.sha256()));
    ObjectNode inventory = root.putObject("inventory");
    inventory.put("digest", inventoryDigest);
    inventory.put("live", liveInventory);
    if (destination != null) {
      inventory.put("server", destination.server());
      inventory.put("constraintFolder", destination.constraints());
      inventory.put("fieldFolder", destination.fields());
    }
    root.put("ledgerDigest", ledgerDigest);
    root.set("options", options.toJson());
    root.put("pendingWrites", pendingWrites());
    ArrayNode retirements = root.putArray("retirementCandidates");
    retirementCandidates.forEach(retirements::add);
    root.set("statistics", statistics.deepCopy());
    ArrayNode findingArray = root.putArray("findings");
    findings.forEach(finding -> findingArray.add(finding.toJson()));
    return root;
  }

  public String digest() {
    return "sha256:" + Canonical.sha256(Canonical.text(body()));
  }

  public ObjectNode toJson() {
    ObjectNode root = body();
    root.put("digest", digest());
    return root;
  }

  /** Every coded entry of every mapped domain, with the source details the definition cannot carry. */
  public ObjectNode crosswalk() {
    JsonNodeFactory f = JsonNodeFactory.instance;
    ObjectNode root = f.objectNode();
    root.put("format", "cadsr-direct-crosswalk/1");
    root.put("planDigest", digest());
    ObjectNode byDomain = root.putObject("domains");
    for (DomainPlan plan : domains) {
      DomainMapping mapping = plan.mapping;
      if (!plan.usable() || mapping.entries().isEmpty()) {
        continue;
      }
      ObjectNode domain = byDomain.putObject(plan.key.asString());
      domain.put("targetId", plan.targetId);
      domain.put("targetVersion", plan.targetVersion);
      ObjectNode source = mapping.source();
      if (mapping.hasCodeCollisions() && source != null) {
        domain.set("codeCollisions", source.required("codeCollisions").deepCopy());
      }
      ArrayNode entries = domain.putArray("entries");
      for (CodedEntry entry : mapping.entries()) {
        entries.add(entry.toCrosswalkJson());
      }
    }
    return root;
  }
}
