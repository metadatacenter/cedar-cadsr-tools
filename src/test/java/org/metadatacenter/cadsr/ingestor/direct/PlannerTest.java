package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.DomainState;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.FieldAction;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;
import org.metadatacenter.cadsr.ingestor.direct.plan.Planner;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.domain;

/** Offline planning: determinism, conflicts and the CDEs that are not converted. */
class PlannerTest {

  private static ImportPlan plan(String xml) {
    return plan(xml, ImportOptions.defaults());
  }

  private static ImportPlan plan(String xml, ImportOptions options) {
    return new Planner(options).plan(CadsrXmlReader.readXml("export.xml", xml), Inventory.offline(),
        Ledger.inMemory());
  }

  private static ImportPlan.FieldPlan field(ImportPlan plan, String publicId) {
    return plan.fields.stream().filter(f -> f.cdePublicId.equals(publicId)).findFirst().orElseThrow();
  }

  private static String a() {
    return Synthetic.cde("7700001", "1").domain(ApplierTest.smoking("1")).xml();
  }

  private static String b() {
    return Synthetic.cde("7700002", "1").domain(ApplierTest.smoking("1")).xml();
  }

  @Test
  void thePlanDigestIsStableAcrossRepeatsAndRecordOrder() {
    ImportPlan first = plan(Synthetic.export(a(), b()));
    ImportPlan again = plan(Synthetic.export(a(), b()));
    assertEquals(first.digest(), again.digest());
    assertEquals(first.toJson(), again.toJson());
    ImportPlan reordered = plan(Synthetic.export(b(), a()));
    assertEquals(first.body().get("domains"), reordered.body().get("domains"));
    assertEquals(first.body().get("fields"), reordered.body().get("fields"));
    assertFalse(first.liveInventory);
    assertEquals(3, first.pendingWrites(), "One definition and two fields");
  }

  @Test
  void optionsChangeTheDigest() {
    String xml = Synthetic.export(a());
    assertNotEquals(plan(xml).digest(), plan(xml, ImportOptions.defaults().withAllowWidening(true)).digest());
  }

  @Test
  void conflictingRecordsOfOneDomainVersionConvertNothing() {
    String other = Synthetic.cde("7700003", "1")
        .domain(ApplierTest.smoking("1").pv("09", "Refused", "6510009")).xml();
    ImportPlan plan = plan(Synthetic.export(a(), other));
    ImportPlan.DomainPlan domain = domain(plan, new DomainKey("8500001", "1"));
    assertEquals(DomainState.CONFLICT, domain.state);
    assertEquals("conflicting-domain-records", domain.reasonCode);
    assertEquals(FieldAction.UNCONVERTED, field(plan, "7700001").action);
    assertEquals(FieldAction.UNCONVERTED, field(plan, "7700003").action);
    assertEquals(0, plan.pendingWrites());
  }

  @Test
  void identicalDuplicateRecordsMergeAndDifferentOnesConflict() {
    ImportPlan merged = plan(Synthetic.export(a(), a()));
    assertEquals(1, merged.fields.size());
    assertEquals(FieldAction.CREATE_BOUND, merged.fields.get(0).action);

    String renamed = Synthetic.cde("7700001", "1").name("Another name").domain(ApplierTest.smoking("1")).xml();
    ImportPlan conflicting = plan(Synthetic.export(a(), renamed));
    assertEquals("conflicting-cde-records", field(conflicting, "7700001").reasonCode);
  }

  @Test
  void onlyReleasedCdesAreConverted() {
    String draft = Synthetic.cde("7700004", "1").status("DRAFT NEW").domain(ApplierTest.smoking("1")).xml();
    ImportPlan plan = plan(Synthetic.export(draft));
    assertEquals("unsupported-workflow-status", field(plan, "7700004").reasonCode);
    assertEquals(FieldAction.UNCONVERTED, field(plan, "7700004").action);
  }

  @Test
  void aDomainMappedForTwoVersionsFormsOneSeries() {
    String v2 = Synthetic.cde("7700001", "2").domain(ApplierTest.smoking("2").pv("04", "Unknown", "6510004")).xml();
    ImportPlan plan = plan(Synthetic.export(a(), v2));
    ImportPlan.DomainPlan first = domain(plan, new DomainKey("8500001", "1"));
    ImportPlan.DomainPlan second = domain(plan, new DomainKey("8500001", "2"));
    assertEquals(ImportPlan.DomainAction.CREATE, first.action);
    assertEquals(ImportPlan.DomainAction.REVISE, second.action);
    assertEquals(first.key, second.predecessorKey);
    assertEquals("1.1.0", second.newVersion);
    assertEquals("1v1", plan.fields.get(0).cdeKey().substring(6));
    assertEquals("1.0.0", plan.fields.get(0).publishVersion);
    assertEquals("2.0.0", plan.fields.get(1).publishVersion);
  }

  @Test
  void aTemporalPlanReportsSourceDetailsAndPlannedPresentationSeparatelyFromTheRules() {
    String day = Synthetic.export(Synthetic.cde("7700011", "1")
        .domain(Synthetic.nonEnumerated("8700011", "1", "DATE").displayFormat("YYYY-MM-DD")).xml());
    String year = Synthetic.export(Synthetic.cde("7700011", "1")
        .domain(Synthetic.nonEnumerated("8700011", "1", "DATE").displayFormat("YYYY")).xml());
    ImportPlan dayPlan = plan(day);
    ImportPlan yearPlan = plan(year);
    ImportPlan.DomainPlan domain = domain(dayPlan, new DomainKey("8700011", "1"));
    assertEquals(ImportPlan.DomainAction.CREATE, domain.action);
    assertEquals(FieldAction.CREATE_BOUND, field(dayPlan, "7700011").action);
    assertEquals("temporal-field", field(dayPlan, "7700011").fieldType);
    assertEquals("YYYY-MM-DD", dayPlan.toJson().at("/domains/0/source/displayFormat").asText());
    assertEquals("DATE", dayPlan.toJson().at("/domains/0/source/datatype").asText());
    assertEquals("year", yearPlan.toJson().at("/fields/0/fieldUi/temporalGranularity").asText());
    assertEquals(domain.mapping.ruleDigest(), domain(yearPlan, new DomainKey("8700011", "1")).mapping.ruleDigest());
    assertNotEquals(dayPlan.digest(), yearPlan.digest(), "The planned presentation is part of the reviewed plan");
  }

  @Test
  void anOrdinaryPlanKeepsItsEarlierShape() {
    ImportPlan plan = plan(Synthetic.export(a()));
    assertFalse(plan.toJson().at("/domains/0").has("source"));
    assertFalse(plan.toJson().at("/fields/0").has("fieldUi"));
  }

  @Test
  void statisticsDescribeSharingAndListSizes() {
    ImportPlan plan = plan(Synthetic.export(a(), b()));
    assertEquals(1, plan.statistics.path("sharedDomains").asInt());
    assertEquals(2, plan.statistics.path("maxUsesOfOneDomain").asInt());
    assertEquals(1, plan.statistics.at("/codedSizeDistribution/2-10").asInt());
    assertEquals(3, plan.crosswalk().at("/domains/8500001v1/entries").size());
  }
}
