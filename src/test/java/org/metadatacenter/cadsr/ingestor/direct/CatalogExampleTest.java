package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;
import org.metadatacenter.cadsr.ingestor.direct.plan.Planner;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.nio.file.Path;
import java.util.List;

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
}
