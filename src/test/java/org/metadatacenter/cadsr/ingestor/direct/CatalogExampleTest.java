package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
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

class CatalogExampleTest {
  @Test void plansTheCheckedInCdeExportWithoutTurningDraftsIntoFields() throws Exception {
    var file = Path.of("src/main/resources/xml/examples/cdes/xml_cde_201510293457_1_UTF8_short.xml");
    var source = CadsrXmlReader.read(List.of(file));
    var plan = new Planner(ImportOptions.defaults()).plan(source, Inventory.offline(), Ledger.inMemory());
    assertEquals(5, plan.fields.size());
    assertEquals(2, plan.statistics.at("/domainKinds/CODED").asInt());
    assertEquals(3, plan.statistics.at("/domainKinds/NUMERIC").asInt());
    assertEquals(4, plan.statistics.at("/fieldActions/CREATE_BOUND").asInt());
    assertEquals(1, plan.statistics.at("/fieldActions/UNCONVERTED").asInt());
    assertEquals("unsupported-workflow-status", plan.field("3265511", "1").reasonCode);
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
    assertEquals(19, plan.statistics.at("/fieldActions/CREATE_BOUND").asInt());
    assertEquals(5, plan.statistics.at("/findingsByCode/ERROR domain-not-published:temporal-binding-unsupported").asInt());
    assertEquals(2, plan.statistics.at("/findingsByCode/ERROR domain-not-published:boolean-binding-unsupported").asInt());
    assertEquals(3, plan.statistics.at("/findingsByCode/ERROR unsupported-workflow-status").asInt());

    var result = ApplierTest.apply(client, ledger, plan);
    assertEquals(0, result.failures(), result.report().toPrettyString());
    assertEquals(17, client.constraintCount());
    assertEquals(19, client.fieldCount());
    // A domain is independent of the workflow status of the CDE that supplied it.
    var used = new HashSet<String>();
    client.fields().values().forEach(f -> used.add(f.at("/_valueConstraintRef/id").asText()));
    assertEquals(16, used.size());
    assertEquals("unsupported-workflow-status", plan.field("2626966", "1").reasonCode);

    var crosswalk = plan.crosswalk().path("domains");
    int answers = 0;
    for (var cde : source.cdes()) {
      var field = plan.field(cde.publicId(), cde.version());
      if (!"controlled-term-field".equals(field.fieldType)) continue;
      Set<String> codes = cde.valueDomain().permissibleValues().stream()
          .map(row -> row.code()).collect(Collectors.toSet());
      var entries = crosswalk.path(field.domainKey.asString()).path("entries");
      var imported = new HashSet<String>();
      entries.forEach(entry -> imported.add(entry.path("code").asText()));
      assertEquals(codes, imported, cde.publicId());
      assertEquals(codes.size(), entries.size(), "Only exact duplicate codes collapse");
      answers += entries.size();
    }
    assertEquals(27, answers);
    var repeat = planner.plan(source, Inventory.load(client, ApplierTest.CONSTRAINTS, ApplierTest.FIELDS, ledger), ledger);
    assertEquals(0, repeat.pendingWrites());
    assertEquals(19, repeat.statistics.at("/fieldActions/ALREADY_BOUND").asInt());
    assertEquals(10, repeat.statistics.at("/fieldActions/UNCONVERTED").asInt());
  }
}
