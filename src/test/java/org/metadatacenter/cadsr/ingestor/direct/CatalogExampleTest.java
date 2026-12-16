package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;
import org.metadatacenter.cadsr.ingestor.direct.plan.Planner;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CatalogExampleTest {
  private static ImportPlan.FieldPlan field(ImportPlan plan, String publicId, String version) {
    return Checks.present(plan.field(publicId, version), "the field plan for " + publicId + "v" + version);
  }

  @Test void plansTheCheckedInCdeExportWithoutTurningDraftsIntoFields() throws Exception {
    var file = Path.of("src/main/resources/xml/examples/cdes/xml_cde_201510293457_1_UTF8_short.xml");
    var source = CadsrXmlReader.read(List.of(file));
    var plan = new Planner(ImportOptions.defaults()).plan(source, Inventory.offline(), Ledger.inMemory());
    assertEquals(5, plan.fields.size());
    assertEquals(2, plan.statistics.at("/domainKinds/CODED").asInt());
    assertEquals(3, plan.statistics.at("/domainKinds/NUMERIC").asInt());
    assertEquals(4, plan.statistics.at("/fieldActions/CREATE_BOUND").asInt());
    assertEquals(1, plan.statistics.at("/fieldActions/UNCONVERTED").asInt());
    assertEquals("unsupported-workflow-status", field(plan, "3265511", "1").reasonCode);
    assertEquals(3, plan.statistics.at("/findingsByCode/WARNING length-not-enforced-for-number").asInt());
  }

  @Test void replaysTheIndividualCdeExamplesAndPreservesEveryDistinctAnswer() throws Exception {
    var source = CadsrXmlReader.read(List.of(Path.of("src/test/resources")));
    var client = ApplierTest.cedar();
    var ledger = Ledger.inMemory();
    var planner = new Planner(ImportOptions.defaults());
    var plan = planner.plan(source, Inventory.load(client, ApplierTest.CONSTRAINTS, ApplierTest.FIELDS, ledger), ledger);
    assertEquals(29, plan.fields.size());
    assertEquals(25, plan.domains.size());
    assertEquals(23, plan.statistics.at("/fieldActions/CREATE_BOUND").asInt());
    // DATE, TIME, DATE/TIME and DATETIME bind. A java.util.Date domain is ambiguous and stays unconverted.
    assertEquals(5, plan.statistics.at("/domainKinds/TEMPORAL").asInt());
    assertTrue(plan.statistics.at("/findingsByCode/ERROR domain-not-published:temporal-binding-unsupported")
        .isMissingNode());
    assertEquals(1, plan.statistics.at("/findingsByCode/ERROR domain-not-published:temporal-datatype-ambiguous").asInt());
    assertEquals("temporal-field", field(plan, "2001826", "3").fieldType);
    assertEquals(2, plan.statistics.at("/findingsByCode/ERROR domain-not-published:boolean-binding-unsupported").asInt());
    assertEquals(3, plan.statistics.at("/findingsByCode/ERROR unsupported-workflow-status").asInt());

    var result = ApplierTest.apply(client, ledger, plan);
    assertEquals(0, result.failures(), result.report().toPrettyString());
    assertEquals(22, client.constraintCount());
    assertEquals(23, client.fieldCount());
    // A domain is independent of the workflow status of the CDE that supplied it.
    var used = new HashSet<String>();
    client.fields().values().forEach(f -> used.add(f.at("/_valueConstraintRef/id").asText()));
    assertEquals(20, used.size());
    var time = ApplierTest.fieldFor(client, "3631725", "1.0.0");
    assertEquals("xsd:time", time.at("/_valueConstraints/temporalType").asText());
    assertEquals("minute", time.at("/_ui/temporalGranularity").asText());
    assertEquals("24h", time.at("/_ui/inputTimeFormat").asText());
    assertEquals("unsupported-workflow-status", field(plan, "2626966", "1").reasonCode);

    var crosswalk = plan.crosswalk().path("domains");
    int answers = 0;
    for (var cde : source.cdes()) {
      var field = field(plan, cde.publicId(), cde.version());
      if (!"controlled-term-field".equals(field.fieldType)) continue;
      Set<String> codes = Checks.present(cde.valueDomain(), "the value domain of " + cde.publicId())
          .permissibleValues().stream()
          .map(row -> row.code()).collect(Collectors.toSet());
      var domainKey = Checks.present(field.domainKey, "the value domain key of " + cde.publicId());
      var entries = crosswalk.path(domainKey.asString()).path("entries");
      var imported = new HashSet<String>();
      entries.forEach(entry -> imported.add(entry.path("code").asText()));
      assertEquals(codes, imported, cde.publicId());
      assertEquals(codes.size(), entries.size(), "Only exact duplicate codes collapse");
      answers += entries.size();
    }
    assertEquals(27, answers);
    var repeat = planner.plan(source, Inventory.load(client, ApplierTest.CONSTRAINTS, ApplierTest.FIELDS, ledger), ledger);
    assertEquals(0, repeat.pendingWrites());
    assertEquals(23, repeat.statistics.at("/fieldActions/ALREADY_BOUND").asInt());
    assertEquals(6, repeat.statistics.at("/fieldActions/UNCONVERTED").asInt());
  }
}
