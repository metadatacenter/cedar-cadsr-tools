package org.metadatacenter.cadsr.ingestor.direct.apply;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.metadatacenter.cadsr.ingestor.direct.mapping.RuleComparator;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.DomainPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.FieldAction;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.FieldPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory.FieldRecord;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.util.Map;
import java.util.TreeMap;

/**
 * Compares the CEDAR state after an import with the source, the ledger and the plan. A reconciled catalog is one
 * whose fresh plan has no pending writes and whose bound fields store exactly the rules of their revisions.
 *
 * <p>The reconciliation also compares each new field revision with the revision it replaced, to show how the
 * accepted answers changed, and lists every revision the importer created, for the rollback procedure.
 */
public final class Reconciler {

  private static final JsonNodeFactory F = JsonNodeFactory.instance;

  private Reconciler() {
  }

  /** The reconciliation summary of a plan computed after an apply run against a fresh inventory. */
  public static ObjectNode reconcile(ImportPlan plan, Inventory inventory, Ledger ledger) {
    ObjectNode root = F.objectNode();
    root.put("format", "cadsr-direct-reconciliation/1");
    root.put("planDigest", plan.digest());
    root.put("pendingWrites", plan.pendingWrites());
    root.put("reconciled", plan.pendingWrites() == 0 && errors(plan, "bound-rules-differ") == 0);
    root.set("statistics", plan.statistics.deepCopy());

    ObjectNode counts = root.putObject("counts");
    counts.put("domainsPublishedOrReused", plan.domains.stream()
        .filter(d -> d.action == ImportPlan.DomainAction.REUSE).count());
    counts.put("domainsUnsupported", plan.domains.stream()
        .filter(d -> d.state == ImportPlan.DomainState.UNSUPPORTED).count());
    counts.put("domainsConflicting", plan.domains.stream()
        .filter(d -> d.state == ImportPlan.DomainState.CONFLICT).count());
    counts.put("domainsBlocked", plan.domains.stream()
        .filter(d -> d.state == ImportPlan.DomainState.BLOCKED).count());
    counts.put("fieldsBound", plan.fields.stream().filter(f -> f.action == FieldAction.ALREADY_BOUND).count());
    counts.put("fieldsRetained", plan.fields.stream().filter(f -> f.action == FieldAction.RETAIN).count());
    counts.put("fieldsUnconverted", plan.fields.stream().filter(f -> f.action == FieldAction.UNCONVERTED).count());
    counts.put("fieldsPending", plan.fields.stream().filter(FieldPlan::writes).count());
    counts.put("retirementCandidates", plan.retirementCandidates.size());
    counts.put("boundRulesDiffer", errors(plan, "bound-rules-differ"));

    ArrayNode unconverted = root.putArray("unconverted");
    for (FieldPlan field : plan.fields) {
      if (field.action == FieldAction.RETAIN || field.action == FieldAction.UNCONVERTED) {
        unconverted.addObject().put("cde", field.cdeKey()).put("action", field.action.name())
            .put("existingId", field.existingId).put("reasonCode", field.reasonCode)
            .put("reasonDetail", field.reasonDetail);
      }
    }

    // How the accepted answers changed, revision by revision.
    ArrayNode answers = root.putArray("answerComparison");
    Map<String, Integer> verdicts = new TreeMap<>();
    for (Ledger.FieldEntry entry : ledger.fields()) {
      FieldPlan field = plan.field(entry.cdePublicId(), entry.cdeVersion());
      DomainPlan domain = field == null || field.domainKey == null ? null : plan.domain(field.domainKey);
      if (domain == null || domain.mapping == null || !domain.mapping.isMapped()) {
        continue;
      }
      FieldRecord before = inventory.field(entry.predecessorId());
      String beforeSource;
      RuleComparator.Comparison comparison;
      if (before != null) {
        beforeSource = "predecessor";
        comparison = RuleComparator.compare(before.effectiveRules(), domain.mapping);
      } else if (entry.snapshotFile() != null) {
        beforeSource = "snapshot " + entry.snapshotFile();
        comparison = null;
      } else {
        beforeSource = "none";
        comparison = null;
      }
      String verdict = comparison == null ? "NEW_OR_SNAPSHOT" : comparison.verdict().name();
      verdicts.merge(verdict, 1, Integer::sum);
      ObjectNode n = answers.addObject();
      n.put("cde", entry.cdeKey());
      n.put("before", beforeSource);
      n.put("beforeId", entry.predecessorId());
      n.put("afterId", entry.fieldId());
      n.put("afterVersion", entry.fieldVersion());
      n.put("verdict", verdict);
      ArrayNode details = n.putArray("details");
      if (comparison != null) {
        comparison.details().forEach(details::add);
      }
    }
    ObjectNode verdictCounts = root.putObject("answerVerdicts");
    verdicts.forEach(verdictCounts::put);

    ArrayNode errors = root.putArray("errors");
    for (Finding finding : plan.findings) {
      if (finding.severity() == Finding.Severity.ERROR) {
        errors.add(finding.toJson());
      }
    }
    // No further writes can be planned for an unsupported CDE. A stable replay alone cannot
    // establish that the complete catalog was converted.
    root.put("complete", root.path("reconciled").asBoolean() && plan.liveInventory
        && !plan.fields.isEmpty() && errors.isEmpty() && unconverted.isEmpty());
    return root;
  }

  /**
   * Every revision the importer wrote, grouped for the rollback procedure. Nothing here is executed automatically.
   */
  public static ObjectNode rollback(Ledger ledger) {
    ObjectNode root = F.objectNode();
    root.put("format", "cadsr-direct-rollback/1");
    ArrayNode successors = root.putArray("fieldSuccessors");
    ArrayNode inPlace = root.putArray("fieldsBoundInPlace");
    ArrayNode created = root.putArray("fieldsCreated");
    for (Ledger.FieldEntry entry : ledger.fields()) {
      ObjectNode n = F.objectNode();
      n.put("cde", entry.cdeKey());
      n.put("fieldId", entry.fieldId());
      n.put("fieldVersion", entry.fieldVersion());
      n.put("stage", entry.stage());
      n.put("constraintId", entry.constraintId());
      n.put("constraintVersion", entry.constraintVersion());
      if (entry.predecessorId() != null) {
        n.put("predecessorId", entry.predecessorId());
        n.put("predecessorVersion", entry.predecessorVersion());
        successors.add(n);
      } else if (entry.snapshotFile() != null) {
        n.put("snapshotFile", entry.snapshotFile());
        inPlace.add(n);
      } else {
        created.add(n);
      }
    }
    ArrayNode constraints = root.putArray("constraints");
    for (Ledger.DomainEntry entry : ledger.domains()) {
      constraints.addObject().put("domain", entry.key().asString()).put("constraintId", entry.constraintId())
          .put("cedarVersion", entry.cedarVersion()).put("status", entry.status())
          .put("predecessorId", entry.predecessorId()).put("ruleDigest", entry.ruleDigest());
    }
    ArrayNode log = root.putArray("events");
    ledger.events().forEach(log::add);
    return root;
  }

  private static long errors(ImportPlan plan, String code) {
    return plan.findings.stream().filter(f -> f.code().equals(code)).count();
  }
}
