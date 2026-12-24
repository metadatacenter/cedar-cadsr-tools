package org.metadatacenter.cadsr.ingestor.direct.plan;

import com.fasterxml.jackson.databind.JsonNode;
import org.jspecify.annotations.Nullable;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.metadatacenter.cadsr.ingestor.cde.CadsrStatus;
import org.metadatacenter.cadsr.ingestor.direct.mapping.Canonical;
import org.metadatacenter.cadsr.ingestor.direct.mapping.DomainMapper;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.mapping.RuleComparator;
import org.metadatacenter.cadsr.ingestor.direct.mapping.TemporalFields;
import org.metadatacenter.cadsr.ingestor.direct.model.CodedEntry;
import org.metadatacenter.cadsr.ingestor.direct.model.ConstraintKind;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.model.Versions;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.DomainAction;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.DomainPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.DomainState;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.FieldAction;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.FieldPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory.ConstraintRecord;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory.FieldRecord;
import org.metadatacenter.cadsr.ingestor.direct.source.BooleanReview;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.source.SourceCde;
import org.metadatacenter.cadsr.ingestor.direct.source.SourcePermissibleValue;
import org.metadatacenter.cadsr.ingestor.direct.source.SourceValueDomain;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger.DomainEntry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Derives an {@link ImportPlan} from local caDSR records, a ledger and a read-only CEDAR inventory. Planning makes no
 * CEDAR request and writes nothing.
 *
 * <p>Domains are indexed independently of CDEs: every distinct value domain key is mapped once, and all CDEs that
 * carry it share the resulting definition. When two records assert different rules for the same key, the key is a
 * conflict and no record wins. A domain that cannot be published leaves every CDE that uses it unconverted, and an
 * existing field for such a CDE is retained unchanged.
 */
public final class Planner {

  private static final JsonNodeFactory F = JsonNodeFactory.instance;

  private final ImportOptions options;
  private final DomainMapper mapper;

  public Planner(ImportOptions options) {
    this.options = Objects.requireNonNull(options);
    this.mapper = new DomainMapper(options);
  }

  private record CdeKey(String publicId, String version) implements Comparable<CdeKey> {
    @Override
    public int compareTo(CdeKey o) {
      int c = Versions.compareNumericAware(publicId, o.publicId);
      return c != 0 ? c : Versions.compareNumericAware(version, o.version);
    }

    String asString() {
      return publicId + "v" + version;
    }
  }

  /** The latest CEDAR revision of a domain's series, existing or planned in this run. */
  private record Head(@Nullable String id, @Nullable DomainKey plannedKey, String version) {
  }

  public ImportPlan plan(CadsrXmlReader.ReadResult source, Inventory inventory, Ledger ledger) {
    if (options.nativeBoolean() && inventory.live()) {
      throw new IllegalArgumentException("Boolean planning requires an offline inventory");
    }
    Set<Finding> findings = new LinkedHashSet<>(source.findings());
    findings.addAll(inventory.findings());

    // CDE records, grouped by CDE key. Exact duplicates collapse; different records under one key conflict.
    Map<CdeKey, List<SourceCde>> byCde = new TreeMap<>();
    for (SourceCde cde : source.cdes()) {
      byCde.computeIfAbsent(new CdeKey(cde.publicId(), cde.version()), k -> new ArrayList<>()).add(cde);
    }
    Set<CdeKey> conflictingCdes = new TreeSet<>();
    for (Map.Entry<CdeKey, List<SourceCde>> entry : byCde.entrySet()) {
      Set<String> prints = new LinkedHashSet<>();
      entry.getValue().forEach(cde -> prints.add(fingerprint(cde)));
      if (prints.size() > 1) {
        conflictingCdes.add(entry.getKey());
        findings.add(Finding.error("conflicting-cde-records", "cde:" + entry.getKey().asString(),
            entry.getValue().size() + " records with this public ID and version differ: " + refs(entry.getValue())
                + ". No record wins; the CDE is not converted."));
      } else if (entry.getValue().size() > 1) {
        findings.add(Finding.info("duplicate-cde-records", "cde:" + entry.getKey().asString(),
            entry.getValue().size() + " identical records were merged."));
      }
    }

    // Domain records, indexed independently of CDEs.
    Map<DomainKey, LinkedHashMap<String, SourceValueDomain>> domainRecords = new TreeMap<>();
    Map<DomainKey, Set<String>> domainRefs = new HashMap<>();
    Map<DomainKey, Set<String>> domainUses = new HashMap<>();
    for (Map.Entry<CdeKey, List<SourceCde>> entry : byCde.entrySet()) {
      for (SourceCde cde : entry.getValue()) {
        DomainKey key = domainKey(cde);
        if (key == null || cde.valueDomain() == null) {
          continue;
        }
        domainRecords.computeIfAbsent(key, k -> new LinkedHashMap<>())
            .putIfAbsent(fingerprint(cde.valueDomain()), cde.valueDomain());
        domainRefs.computeIfAbsent(key, k -> new TreeSet<>()).add(cde.sourceRef());
        domainUses.computeIfAbsent(key, k -> new TreeSet<>(Versions::compareNumericAware))
            .add(entry.getKey().asString());
      }
    }

    Map<DomainKey, DomainPlan> domains = new TreeMap<>();
    for (Map.Entry<DomainKey, LinkedHashMap<String, SourceValueDomain>> entry : domainRecords.entrySet()) {
      DomainPlan plan = mapDomain(entry.getKey(), new ArrayList<>(entry.getValue().values()), findings);
      plan.usedBy.addAll(domainUses.getOrDefault(entry.getKey(), Set.of()));
      plan.sourceRefs.addAll(domainRefs.getOrDefault(entry.getKey(), Set.of()));
      domains.put(entry.getKey(), plan);
    }
    planDomainActions(domains, inventory, ledger, findings);

    List<FieldPlan> fields = new ArrayList<>();
    Set<String> exportFieldKeys = new LinkedHashSet<>();
    for (Map.Entry<CdeKey, List<SourceCde>> entry : byCde.entrySet()) {
      SourceCde cde = entry.getValue().get(0);
      exportFieldKeys.add(cde.publicId() + "|" + Versions.cdeFieldVersion(cde.version()));
      fields.add(planField(cde, conflictingCdes.contains(entry.getKey()), domains, inventory, ledger, findings));
    }

    List<ObjectNode> retirements = retirementCandidates(inventory, exportFieldKeys);
    List<Finding> sorted = new ArrayList<>(findings);
    sorted.sort(Finding.ORDER);
    ObjectNode statistics = statistics(source, byCde, domains, fields, sorted);
    return new ImportPlan(options, sortedFiles(source.files()), inventory.live(), inventory.destination(), inventory.digest(),
        ledger.stateDigest(), new ArrayList<>(domains.values()), fields, retirements, sorted, statistics);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Domains

  private DomainPlan mapDomain(DomainKey key, List<SourceValueDomain> records, Set<Finding> findings) {
    List<DomainMapping> mappings = new ArrayList<>();
    for (SourceValueDomain record : records) {
      DomainMapping mapping = mapper.map(record);
      mappings.add(mapping);
      findings.addAll(mapping.findings());
    }
    Set<String> outcomes = new LinkedHashSet<>();
    for (DomainMapping mapping : mappings) {
      String result = mapping.isMapped() ? mapping.ruleDigest() : "unsupported:" + mapping.reasonCode();
      outcomes.add(mapping.hasCodeCollisions() ? result + "/" + mapping.collisionDigest() : result);
    }
    DomainMapping first = mappings.get(0);
    DomainPlan plan = new DomainPlan(key, first);
    if (outcomes.size() > 1) {
      plan.state = DomainState.CONFLICT;
      plan.mapping = mappings.stream().filter(DomainMapping::isMapped).findFirst().orElse(first);
      plan.reasonCode = "conflicting-domain-records";
      plan.reasonDetail = records.size() + " records of this domain version assert different rules or code histories " + outcomes
          + ". No record wins.";
      findings.add(Finding.error(plan.reasonCode, key.subject(), plan.reasonDetail));
      return plan;
    }
    if (mappings.size() > 1) {
      Set<String> metadata = new LinkedHashSet<>();
      mappings.forEach(m -> metadata.add(m.name() + "|" + m.description()));
      if (metadata.size() > 1) {
        findings.add(Finding.warning("domain-metadata-differs", key.subject(),
            "Records of this domain version share rules but differ in name or definition. The first is used."));
      }
    }
    if (!first.isMapped()) {
      plan.reasonCode = first.reasonCode();
      plan.reasonDetail = first.reasonDetail();
      findings.add(Finding.error(Objects.requireNonNull(first.reasonCode()), key.subject(),
          Objects.requireNonNull(first.reasonDetail())));
    }
    return plan;
  }

  private void planDomainActions(Map<DomainKey, DomainPlan> domains, Inventory inventory, Ledger ledger,
                                 Set<Finding> findings) {
    Map<String, Head> heads = new HashMap<>();
    for (DomainPlan plan : domains.values()) {
      if (plan.state != DomainState.MAPPED) {
        continue;
      }
      DomainKey key = plan.key;
      Head head = heads.computeIfAbsent(key.publicId(), id -> ledgerHead(ledger, id));
      Optional<DomainEntry> recorded = ledger.domain(key);
      if (recorded.isPresent()) {
        planFromLedger(plan, recorded.get(), inventory, findings);
      } else {
        planFromInventory(plan, head, inventory, findings);
      }
      String version = switch (plan.action) {
        case REUSE -> plan.targetVersion;
        case PUBLISH_DRAFT, CREATE, REVISE -> plan.newVersion;
        default -> null;
      };
      if (version != null && (head == null || Versions.compareCedar(version, head.version()) > 0)) {
        String id = plan.action == DomainAction.REUSE ? plan.targetId
            : plan.action == DomainAction.PUBLISH_DRAFT ? plan.draftId : null;
        heads.put(key.publicId(), new Head(id, id == null ? key : null, version));
      }
      if (plan.recovered) {
        findings.add(Finding.info("recovered-from-inventory", key.subject(),
            "The ledger had no entry. Revision " + (plan.targetId != null ? plan.targetId : plan.draftId)
                + " carries this domain key in its name and has identical rules, so it is adopted."));
      }
    }
  }

  private static @Nullable Head ledgerHead(Ledger ledger, String domainPublicId) {
    List<DomainEntry> series = ledger.series(domainPublicId);
    if (series.isEmpty()) {
      return null;
    }
    DomainEntry last = series.get(series.size() - 1);
    return new Head(last.constraintId(), null, Objects.requireNonNull(last.cedarVersion()));
  }

  private static void planFromLedger(DomainPlan plan, DomainEntry entry, Inventory inventory,
                                     Set<Finding> findings) {
    String digest = plan.mapping.mappedDigest();
    if (entry.cedarVersion() == null) {
      stop(plan, DomainState.BLOCKED, "ledger-version-missing",
          "The ledger cannot identify the target CEDAR version of revision " + entry.constraintId() + ".", findings);
      return;
    }
    if (!digest.equals(entry.ruleDigest())) {
      stop(plan, DomainState.CONFLICT, "same-version-body-changed", "Revision " + entry.constraintId()
          + " already holds this source version with rule digest " + entry.ruleDigest() + ", but the export now "
          + "states " + digest + ". Same source version, different rules: nothing is published.", findings);
      return;
    }
    if (!Objects.equals(entry.collisionDigest(), plan.mapping.collisionDigest())) {
      stop(plan, DomainState.CONFLICT, "same-version-code-history-changed",
          "Code meanings changed for the same source revision. Review the current and prior export before reusing it.",
          findings);
      return;
    }
    ConstraintRecord record = inventory.constraint(entry.constraintId());
    if (inventory.live() && record == null) {
      stop(plan, DomainState.BLOCKED, "ledger-target-missing", "The ledger names revision "
          + entry.constraintId() + ", which the inventory cannot read. It is not recreated automatically.", findings);
      return;
    }
    if (entry.published()) {
      if (record != null && (!record.published() || !Objects.equals(record.version(), entry.cedarVersion())
          || !digest.equals(record.ruleDigest()))) {
        stop(plan, DomainState.BLOCKED, "ledger-target-differs", "Revision " + entry.constraintId()
            + " no longer matches the ledger: status " + record.status() + ", version " + record.version()
            + ", digest " + record.ruleDigest() + ".", findings);
        return;
      }
      plan.action = DomainAction.REUSE;
      plan.targetId = entry.constraintId();
      plan.targetVersion = entry.cedarVersion();
      return;
    }
    if (record != null && record.published()) {
      if (digest.equals(record.ruleDigest())) {
        plan.action = DomainAction.REUSE;
        plan.targetId = record.id();
        plan.targetVersion = record.version();
        plan.recovered = true;
      } else {
        stop(plan, DomainState.BLOCKED, "ledger-target-differs", "Draft " + entry.constraintId()
            + " was published with different rules.", findings);
      }
      return;
    }
    if (record != null && !digest.equals(record.ruleDigest())) {
      // The ledger proves this run's predecessor created the draft, for example a successor interrupted before its
      // rules were replaced. Applying rewrites the rules and verifies them before publishing.
      findings.add(Finding.info("draft-rules-pending", plan.key.subject(), "Draft " + entry.constraintId()
          + " does not hold the planned rules yet. They are written before publication."));
    }
    plan.action = DomainAction.PUBLISH_DRAFT;
    plan.draftId = entry.constraintId();
    plan.newVersion = entry.cedarVersion();
    plan.predecessorId = entry.predecessorId();
  }

  private static void planFromInventory(DomainPlan plan, @Nullable Head head, Inventory inventory, Set<Finding> findings) {
    String digest = plan.mapping.mappedDigest();
    List<ConstraintRecord> named = inventory.constraintsNamedFor(plan.key);
    List<ConstraintRecord> same = new ArrayList<>();
    for (ConstraintRecord record : named) {
      if (digest.equals(record.ruleDigest())) {
        same.add(record);
      }
    }
    if (!same.isEmpty()) {
      if (same.stream().anyMatch(record -> record.published() && record.version() == null)) {
        stop(plan, DomainState.BLOCKED, "inventory-version-missing",
            "A matching published revision has no CEDAR version. It cannot be used as a binding.", findings);
        return;
      }
      Optional<ConstraintRecord> published = same.stream().filter(ConstraintRecord::published)
          .min(Comparator.comparing(ConstraintRecord::version, Versions::compareCedar));
      if (published.isPresent()) {
        if (same.stream().filter(ConstraintRecord::published).count() > 1) {
          findings.add(Finding.warning("duplicate-published-revisions", plan.key.subject(),
              "More than one published revision carries this key with identical rules. The lowest version is used."));
        }
        plan.action = DomainAction.REUSE;
        plan.targetId = published.get().id();
        plan.targetVersion = published.get().version();
      } else {
        ConstraintRecord draft = same.get(0);
        ConstraintRecord previous = inventory.constraint(draft.previousVersion());
        plan.action = DomainAction.PUBLISH_DRAFT;
        plan.draftId = draft.id();
        plan.predecessorId = draft.previousVersion();
        plan.newVersion = previous != null && previous.version() != null ? Versions.nextMinor(previous.version())
            : "1.0.0";
      }
      plan.recovered = true;
      return;
    }
    if (!named.isEmpty()) {
      stop(plan, DomainState.CONFLICT, "inventory-body-differs", "Revision " + named.get(0).id()
          + " carries this source version in its name but holds different rules. Nothing is published.", findings);
      return;
    }
    if (head == null) {
      plan.action = DomainAction.CREATE;
      plan.newVersion = "1.0.0";
    } else {
      plan.action = DomainAction.REVISE;
      plan.predecessorId = head.id();
      plan.predecessorKey = head.plannedKey();
      plan.predecessorVersion = head.version();
      plan.newVersion = Versions.nextMinor(head.version());
    }
  }

  private static void stop(DomainPlan plan, DomainState state, String code, String detail, Set<Finding> findings) {
    plan.state = state;
    plan.action = DomainAction.NONE;
    plan.reasonCode = code;
    plan.reasonDetail = detail;
    findings.add(Finding.error(code, plan.key.subject(), detail));
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Fields

  private FieldPlan planField(SourceCde cde, boolean conflicting, Map<DomainKey, DomainPlan> domains,
                              Inventory inventory, Ledger ledger, Set<Finding> findings) {
    FieldPlan plan = new FieldPlan(cde.publicId(), cde.version(), FieldAction.UNCONVERTED);
    plan.domainKey = domainKey(cde);
    String label = cde.longName() != null ? cde.longName()
        : cde.preferredName() != null ? cde.preferredName() : "caDSR CDE";
    plan.name = label + " (" + cde.publicId() + ")";
    plan.description = cde.preferredDefinition() != null ? cde.preferredDefinition()
        : "caDSR CDE " + cde.publicId() + " version " + cde.version() + ".";
    plan.preferredQuestion = cde.preferredQuestion();
    plan.alternateQuestions = cde.alternateQuestions();
    plan.cadsrCategoryIds = cde.categoryIds();
    String subject = "cde:" + plan.cdeKey();

    FieldRecord head = null;
    FieldRecord origin = null;
    String fieldVersion = Versions.cdeFieldVersion(cde.version());
    Optional<Ledger.FieldEntry> recorded = ledger.field(cde.publicId(), cde.version());
    FieldRecord previous = recorded.isPresent() ? inventory.field(recorded.get().fieldId()) : null;
    if (recorded.isPresent() && previous != null) {
      head = inventory.head(previous);
      origin = inventory.field(recorded.get().predecessorId());
    } else {
      if (recorded.isPresent() && inventory.live()) {
        return refuse(plan, null, "ledger-field-missing", "The ledger names field "
            + recorded.get().fieldId() + ", which the inventory cannot read.", findings);
      }
      List<FieldRecord> origins = inventory.fieldsFor(cde.publicId(), fieldVersion);
      if (origins.size() > 1) {
        List<String> ids = origins.stream().map(FieldRecord::id).toList();
        return refuse(plan, null, "ambiguous-existing-fields",
            origins.size() + " existing fields carry this CDE identity: " + ids + ".", findings);
      }
      if (origins.size() == 1) {
        origin = origins.get(0);
        head = inventory.head(origin);
      }
    }
    if (head != null) {
      plan.existingId = head.id();
      plan.existingVersion = head.version();
      plan.existingStatus = head.status();
    }

    if (conflicting) {
      return refuse(plan, head, "conflicting-cde-records", "Records of this CDE version differ.", findings);
    }
    if (cde.workflowStatus() == null || !CadsrStatus.STATUS_LIST.contains(cde.workflowStatus())) {
      return refuse(plan, head, "unsupported-workflow-status", "Workflow status " + cde.workflowStatus()
          + " is not imported, as in the legacy importer.", findings);
    }
    if (plan.domainKey == null) {
      return refuse(plan, head, "domain-identity-missing", "The CDE has no value domain public ID and version.",
          findings);
    }
    DomainPlan domain = domains.get(plan.domainKey);
    if (domain == null || !domain.usable()) {
      String reason = domain == null ? "domain-missing" : domain.reasonCode;
      return refuse(plan, head, "domain-not-published:" + reason, "Value domain " + plan.domainKey
          + " is not published: " + (domain == null ? "no record" : domain.reasonDetail), findings);
    }
    DomainMapping mapping = domain.mapping;
    plan.fieldType = mapping.mappedKind().fieldType();
    if (mapping.fieldUi() != null) {
      plan.fieldUi = mapping.fieldUi().deepCopy();
    }

    boolean createdByImporter = head == null
        || (recorded.isPresent() && recorded.get().predecessorId() == null
        && Objects.equals(recorded.get().fieldId(), head.id()) && origin == null);
    if (createdByImporter) {
      // Categories are attached only to fields this importer creates. A successor revision carries its
      // predecessor's categories over, and an existing field keeps the categories it has.
      List<String> cedarCategories = new ArrayList<>();
      for (String cadsrId : cde.categoryIds()) {
        Set<String> resolved = inventory.categoriesFor(cadsrId);
        if (resolved.isEmpty() && inventory.live()) {
          findings.add(Finding.warning("category-not-found", subject,
              "Category " + cadsrId + " is not in the CEDAR category tree. Run the category update first."));
        }
        cedarCategories.addAll(resolved);
      }
      List<String> resolvedIds = inventory.collapseToMostSpecific(cedarCategories);
      if (resolvedIds.isEmpty() && inventory.cadsrRootCategoryId() != null) {
        resolvedIds = List.of(inventory.cadsrRootCategoryId());
      }
      plan.cedarCategoryIds = resolvedIds;
    }
    if (head == null) {
      plan.action = FieldAction.CREATE_BOUND;
      plan.publishVersion = fieldVersion;
      return plan;
    }

    JsonNode properties = head.body().get("properties");
    if (properties != null && properties.isObject() && !properties.has(mapping.mappedKind().instanceKey())) {
      return refuse(plan, head, "existing-field-shape-incompatible", "Field " + head.id()
          + " stores answers without " + mapping.mappedKind().instanceKey() + ". Rebinding it as a "
          + mapping.mappedKind().fieldType() + " would change the shape of recorded answers.", findings);
    }
    String familyProblem = familyProblem(head, mapping);
    if (familyProblem != null) {
      return refuse(plan, head, "existing-field-shape-incompatible", familyProblem, findings);
    }
    if (mapping.kind() == ConstraintKind.TEMPORAL) {
      String presentationProblem = temporalPresentationProblem(head, mapping);
      if (presentationProblem != null) {
        return refuse(plan, head, "existing-field-presentation-incompatible", presentationProblem, findings);
      }
      String granularity = TemporalFields.effective(head.body(), TemporalFields.UI_GRANULARITY).asText(null);
      String planned = Objects.requireNonNull(mapping.fieldUi()).path(TemporalFields.UI_GRANULARITY).asText(null);
      if (planned != null && granularity != null && !granularity.equals(planned)) {
        findings.add(Finding.info("temporal-presentation-kept", subject, "Field " + head.id() + " shows granularity "
            + granularity + ". The source display format suggests " + planned + ". Presentation is local to the "
            + "field and is kept."));
      }
    }
    boolean exactBinding = domain.action == DomainAction.REUSE
        && Objects.equals(head.boundId(), domain.targetId) && Objects.equals(head.boundVersion(), domain.targetVersion);
    if (mapping.kind() == ConstraintKind.TEMPORAL && mapping.mappedRules().has("granularity")
        && (!exactBinding || !RuleComparator.verifyProjection(head.effectiveRules(), mapping).isEmpty())) {
      return refuse(plan, head, "temporal-review-required", "Existing fields require explicit review before sharing "
          + "temporal rules.", findings);
    }
    boolean duration = mapping.source() != null && mapping.source().has("durationProfile");
    if (duration || mapping.hasCodeCollisions() || ledger.hasCodeHistory(head.boundId())) {
      // A past answer carries neither the intended code meaning nor a guarantee of the new duration format.
      List<String> drift = exactBinding ? RuleComparator.verifyProjection(head.effectiveRules(), mapping) : List.of();
      if (!drift.isEmpty()) {
        findings.add(Finding.error("bound-rules-differ", subject, "Field " + head.id()
            + " is bound to the target revision but stores different effective rules: " + drift));
      }
      if (!exactBinding || !drift.isEmpty() || !(head.published() || createdBound(head, recorded.orElse(null), domain))) {
        String why = !exactBinding ? "the field is not bound to this revision"
            : !drift.isEmpty() ? "its effective rules differ" : "the origin of the draft binding is unconfirmed";
        if (duration) {
          return refuse(plan, head, "duration-review-required", "For field " + head.id() + " and domain " + domain.key
              + ", " + why + ". Review existing answers before adopting this duration format.", findings);
        }
        return refuse(plan, head, "code-meaning-review-required", "For field " + head.id()
            + " and domain " + domain.key + ", a submitted code has multiple meanings and "
            + why + ". Review the recorded answers before binding this field.", findings);
      }
    }
    if (exactBinding) {
      if (head.published()) {
        plan.action = FieldAction.ALREADY_BOUND;
      } else {
        plan.action = FieldAction.PUBLISH_BOUND_DRAFT;
        plan.publishVersion = draftPublishVersion(head, fieldVersion);
      }
      List<String> problems = RuleComparator.verifyProjection(head.effectiveRules(), mapping);
      if (!problems.isEmpty()) {
        findings.add(Finding.error("bound-rules-differ", subject, "Field " + head.id()
            + " is bound to the target revision but stores different effective rules: " + problems));
      }
      return plan;
    }

    RuleComparator.Comparison comparison = RuleComparator.compare(head.effectiveRules(), mapping);
    plan.comparison = comparison.verdict().name();
    List<String> review = RuleComparator.reviewReasons(head.effectiveRules(), mapping);
    if (!review.isEmpty()) {
      return refuse(plan, head, "rebind-review-required", "An equivalent binding of field " + head.id()
          + " to domain " + domain.key + " is not proved. " + String.join(" ", review), findings);
    }
    if (comparison.blocksWithoutOverride() && !options.allowWidening()) {
      return refuse(plan, head, "would-widen-existing-field", "Rebinding field " + head.id() + " would be "
          + comparison.verdict() + ": " + comparison.details(), findings);
    }
    switch (comparison.verdict()) {
      case UNVERIFIABLE -> findings.add(Finding.warning("legacy-membership-unverifiable", subject,
          String.join(" ", comparison.details())));
      case NARROWED -> findings.add(Finding.warning("rebinding-narrows", subject,
          "Existing answers outside the new rules will no longer validate. " + comparison.details()));
      case WIDENED, CHANGED -> findings.add(Finding.warning("widening-allowed", subject,
          "Widening was explicitly allowed. " + comparison.details()));
      default -> {
      }
    }
    if (head.published()) {
      if (head.version() == null) {
        return refuse(plan, head, "existing-field-version-missing",
            "Cannot derive a successor version for published field " + head.id() + ".", findings);
      }
      plan.action = FieldAction.SUCCESSOR_AND_BIND;
      plan.publishVersion = Versions.nextPatch(head.version());
      if (origin != null && Objects.equals(origin.id(), head.id())) {
        findings.add(Finding.info("field-successor-version", subject, "Successor " + plan.publishVersion
            + " replaces " + head.version() + ". Its version no longer equals the padded CDE version."));
      }
    } else {
      plan.action = FieldAction.UPDATE_DRAFT;
      plan.publishVersion = draftPublishVersion(head, fieldVersion);
    }
    return plan;
  }

  /** Only retry an interrupted publication of a new field this importer created with the exact binding. */
  private static boolean createdBound(FieldRecord head, Ledger.@Nullable FieldEntry recorded, DomainPlan domain) {
    return recorded != null && Objects.equals(recorded.fieldId(), head.id())
        && recorded.predecessorId() == null && head.previousVersion() == null && "created".equals(recorded.stage())
        && Objects.equals(recorded.constraintId(), domain.targetId)
        && Objects.equals(recorded.constraintVersion(), domain.targetVersion);
  }

  /**
   * Why an existing field belongs to a different field family than the definition, or null. Temporal and literal
   * fields both store {@code @value}, so the input type and temporal type decide. A field without temporal traits is
   * never rebound as a temporal field, and a temporal field is never rebound to another family or to another
   * temporal type, because its recorded answers carry that type.
   */
  static @Nullable String familyProblem(FieldRecord head, DomainMapping mapping) {
    JsonNode body = head.body();
    String problem = TemporalFields.durationProblem(body, mapping);
    if (problem != null) return problem;
    if (mapping.kind() != ConstraintKind.TEMPORAL) {
      if (TemporalFields.hasTemporalTrait(body)) {
        return "Field " + head.id() + " stores temporal answers. Rebinding it as a " + mapping.mappedKind().fieldType()
            + " would change the shape of recorded answers.";
      }
      return null;
    }
    if (!TemporalFields.isTemporalField(body)) {
      return "Field " + head.id() + " is not a temporal field. Rebinding it as a temporal-field would change the "
          + "shape of recorded answers.";
    }
    String current = body.path("_valueConstraints").path(TemporalFields.TEMPORAL_TYPE).asText(null);
    String planned = mapping.mappedRules().path("datatype").asText();
    if (current != null && !current.equals(planned)) {
      return "Field " + head.id() + " stores " + current + " answers. Rebinding it to " + planned
          + " would change the type of recorded answers.";
    }
    return null;
  }

  /** Why the existing presentation of a temporal field cannot show the planned temporal type, or null. */
  private static @Nullable String temporalPresentationProblem(FieldRecord head, DomainMapping mapping) {
    String profileProblem = TemporalFields.profileProblem(head.body(), mapping);
    if (profileProblem != null) return profileProblem;
    String clockProblem = TemporalFields.clockProblem(head.body(), mapping);
    if (clockProblem != null) return clockProblem;
    String planned = mapping.mappedRules().path("datatype").asText();
    String granularity = TemporalFields.effective(head.body(), TemporalFields.UI_GRANULARITY).asText(null);
    if (granularity != null && !TemporalFields.allowsGranularity(planned, granularity)) {
      return "Field " + head.id() + " shows granularity " + granularity + ", which a " + planned
          + " field cannot show. The presentation is not coerced.";
    }
    return null;
  }

  private static String draftPublishVersion(FieldRecord head, String fieldVersion) {
    return head.previousVersion() != null && head.version() != null ? head.version() : fieldVersion;
  }

  private static FieldPlan refuse(FieldPlan plan, @Nullable FieldRecord head, String code, String detail,
                                  Set<Finding> findings) {
    plan.action = head == null ? FieldAction.UNCONVERTED : FieldAction.RETAIN;
    plan.reasonCode = code;
    plan.reasonDetail = detail;
    findings.add(new Finding(Finding.Severity.ERROR, code, "cde:" + plan.cdeKey(),
        (head == null ? "Not converted. " : "Existing field " + head.id() + " is retained. ") + detail));
    return plan;
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Reports

  private static List<ObjectNode> retirementCandidates(Inventory inventory, Set<String> exportFieldKeys) {
    List<ObjectNode> candidates = new ArrayList<>();
    Set<String> ids = new LinkedHashSet<>();
    inventory.fields().forEach(f -> ids.add(f.id()));
    for (FieldRecord record : inventory.fields()) {
      if (record.identifier() == null || record.version() == null) {
        continue;
      }
      FieldRecord previous = inventory.field(record.previousVersion());
      if (previous != null && Objects.equals(previous.identifier(), record.identifier())) {
        continue;
      }
      if (!exportFieldKeys.contains(record.identifier() + "|" + record.version())) {
        candidates.add(F.objectNode().put("fieldId", record.id()).put("identifier", record.identifier())
            .put("status", record.status()).put("version", record.version()));
      }
    }
    candidates.sort(Comparator.comparing(n -> n.path("fieldId").asText()));
    return candidates;
  }

  private static ObjectNode statistics(CadsrXmlReader.ReadResult source, Map<CdeKey, List<SourceCde>> byCde,
                                       Map<DomainKey, DomainPlan> domains, List<FieldPlan> fields,
                                       List<Finding> findings) {
    ObjectNode s = F.objectNode();
    s.put("cdeRecords", source.cdes().size());
    s.put("distinctCdes", byCde.size());
    s.put("distinctDomains", domains.size());
    long shared = domains.values().stream().filter(d -> d.usedBy.size() > 1).count();
    s.put("sharedDomains", shared);
    s.put("maxUsesOfOneDomain", domains.values().stream().mapToInt(d -> d.usedBy.size()).max().orElse(0));
    ObjectNode states = s.putObject("domainStates");
    ObjectNode actions = s.putObject("domainActions");
    ObjectNode kinds = s.putObject("domainKinds");
    ObjectNode sizes = s.putObject("codedSizeDistribution");
    int[] limits = {1, 10, 50, 200, 1000};
    String[] labels = {"1", "2-10", "11-50", "51-200", "201-1000", ">1000"};
    for (String label : labels) {
      sizes.put(label, 0);
    }
    long legacyIds = 0;
    for (DomainPlan d : domains.values()) {
      increment(states, d.state.name());
      increment(actions, d.action.name());
      if (d.mapping != null && d.mapping.kind() != null) {
        increment(kinds, d.mapping.mappedKind().name());
      }
      if (d.mapping != null && !d.mapping.entries().isEmpty()) {
        long members = d.mapping.entries().stream().filter(CodedEntry::member).count();
        int bucket = labels.length - 1;
        for (int i = 0; i < limits.length; i++) {
          if (members <= limits[i]) {
            bucket = i;
            break;
          }
        }
        increment(sizes, labels[bucket]);
        for (CodedEntry entry : d.mapping.entries()) {
          legacyIds += entry.legacyValueIds().size();
        }
      }
    }
    s.put("legacyValueIds", legacyIds);
    ObjectNode fieldActions = s.putObject("fieldActions");
    fields.forEach(f -> increment(fieldActions, f.action.name()));
    ObjectNode byCode = s.putObject("findingsByCode");
    Map<String, Integer> counts = new TreeMap<>();
    findings.forEach(f -> counts.merge(f.severity() + " " + f.code(), 1, Integer::sum));
    counts.forEach(byCode::put);
    return (ObjectNode) Canonical.sorted(s);
  }

  private static void increment(ObjectNode counts, String key) {
    counts.put(key, counts.path(key).asInt(0) + 1);
  }

  private static List<CadsrXmlReader.SourceFile> sortedFiles(List<CadsrXmlReader.SourceFile> files) {
    List<CadsrXmlReader.SourceFile> sorted = new ArrayList<>(files);
    sorted.sort(Comparator.comparing(CadsrXmlReader.SourceFile::name).thenComparing(CadsrXmlReader.SourceFile::sha256));
    return sorted;
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Fingerprints

  private static @Nullable DomainKey domainKey(SourceCde cde) {
    SourceValueDomain domain = cde.valueDomain();
    if (domain == null || domain.publicId() == null || domain.version() == null) {
      return null;
    }
    return new DomainKey(domain.publicId(), domain.version());
  }

  private String fingerprint(SourceCde cde) {
    ObjectNode n = F.objectNode();
    n.put("publicId", cde.publicId());
    n.put("version", cde.version());
    n.put("longName", cde.longName());
    n.put("preferredName", cde.preferredName());
    n.put("preferredDefinition", cde.preferredDefinition());
    n.put("workflowStatus", cde.workflowStatus());
    n.put("contextName", cde.contextName());
    n.put("preferredQuestion", cde.preferredQuestion());
    ArrayNode alternates = n.putArray("alternateQuestions");
    cde.alternateQuestions().forEach(alternates::add);
    ArrayNode categories = n.putArray("categoryIds");
    cde.categoryIds().forEach(categories::add);
    n.put("valueDomain", cde.valueDomain() == null ? null : fingerprint(cde.valueDomain()));
    return Canonical.sha256(Canonical.text(n));
  }

  private String fingerprint(SourceValueDomain d) {
    ObjectNode n = F.objectNode();
    n.put("publicId", d.publicId());
    n.put("version", d.version());
    n.put("longName", d.longName());
    n.put("preferredName", d.preferredName());
    n.put("preferredDefinition", d.preferredDefinition());
    n.put("datatype", d.datatype());
    n.put("valueDomainType", d.valueDomainType());
    n.put("unitOfMeasure", d.unitOfMeasure());
    n.put("displayFormat", d.displayFormat());
    n.put("minimumLength", d.minimumLength());
    n.put("maximumLength", d.maximumLength());
    n.put("decimalPlace", d.decimalPlace());
    n.put("minimumValue", d.minimumValue());
    // Distinguish reviewed primitives from restricted copies before duplicate rows collapse.
    if (options.nativeBoolean() && BooleanReview.matches(d.datatype())
        && !DomainMapper.ENUMERATED.equals(d.valueDomainType())) {
      n.put("booleanReviewProblem", d.booleanReviewProblem());
      n.put("workflowStatus", d.workflowStatus());
      n.put("contextName", d.contextName());
    }
    n.put("maximumValue", d.maximumValue());
    ArrayNode values = n.putArray("permissibleValues");
    for (SourcePermissibleValue v : d.permissibleValues()) {
      ObjectNode value = values.addObject();
      value.put("code", v.code());
      value.put("meaning", v.meaning());
      value.put("meaningDescription", v.meaningDescription());
      value.put("concepts", v.concepts());
      value.put("conceptOrigin", v.conceptOrigin());
      value.put("conceptDisplayOrder", v.conceptDisplayOrder());
      value.put("beginDate", v.beginDate());
      value.put("endDate", v.endDate());
      value.put("valueMeaningId", v.valueMeaningId());
      value.put("valueMeaningVersion", v.valueMeaningVersion());
      ArrayNode alternates = value.putArray("alternateDefinitions");
      v.alternateDefinitions().forEach(alternates::add);
    }
    return Canonical.sha256(Canonical.text(n));
  }

  private static String refs(List<SourceCde> records) {
    List<String> refs = new ArrayList<>();
    records.forEach(r -> refs.add(r.sourceRef()));
    return refs.toString();
  }
}
