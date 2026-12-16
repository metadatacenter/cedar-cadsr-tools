package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.apply.Applier;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metadatacenter.cadsr.ingestor.direct.DomainMapperTest.map;

class WholeMinuteClockTest {

  private static Synthetic.Domain clock() {
    return Synthetic.nonEnumerated("8700621", "1", "TIME")
        .displayFormat("TIME (HR(24):MN)").lengths("4", "4").decimals("0");
  }

  @Test
  void theClockCarriesZeroDecimalPlacesWithoutInventingANumericRule() throws Exception {
    FakeCedar cedar = ApplierTest.cedar();
    Ledger ledger = Ledger.inMemory();
    String xml = Synthetic.export(Synthetic.cde("7700621", "1").domain(clock()).xml(),
        Synthetic.cde("7700622", "1").domain(clock()).xml());
    ImportPlan plan = ApplierTest.plan(cedar, ledger, xml);
    assertEquals(1, plan.domains.size());
    assertEquals("0", plan.toJson().at("/domains/0/source/decimalPlace").textValue());
    assertTrue(DomainMapperTest.findingCodes(map(clock())).contains("temporal-whole-minute-clock"));
    assertEquals(0, ApplierTest.apply(cedar, ledger, plan).failures());
    for (String id : List.of("7700621", "7700622")) {
      ObjectNode field = ApplierTest.fieldFor(cedar, id, "1.0.0");
      ObjectNode constraint = cedar.constraint(field.at("/_valueConstraintRef/id").asText());
      assertEquals(JsonNodeFactory.instance.objectNode().put("datatype", "xsd:time"),
          constraint.get("_valueConstraints"));
      assertEquals("minute", field.at("/_ui/temporalGranularity").asText());
      assertEquals("24h", field.at("/_ui/inputTimeFormat").asText());
      assertFalse(field.at("/_ui/timezoneEnabled").asBoolean(true));
    }
    assertEquals(0, ApplierTest.plan(cedar, ledger, xml).pendingWrites());
  }

  @Test
  void unitsRangesUnknownPrecisionAndIncompatibleMasksStillBlockBinding() {
    for (Synthetic.Domain other : List.of(clock().unit("min"), clock().decimals("2"),
        clock().lengths(null, "4"), clock().lengths("4", "5"), clock().displayFormat(null),
        clock().displayFormat("hh:mm:rr"), clock().displayFormat("hh:mm:ss:rr"),
        clock().displayFormat("hh:mm"), clock().pv("1", "One", "6100100"),
        Synthetic.nonEnumerated("8700625", "1", "DATE").decimals("0").lengths("4", "4")
            .displayFormat("TIME (HR(24):MN)"),
        Synthetic.nonEnumerated("8700622", "1", "DATETIME").decimals("0").displayFormat("MMDDYYYY"))) {
      assertEquals("temporal-quantity-unsupported", map(other).reasonCode());
    }
    assertEquals("temporal-range-unsupported", map(clock().range("0800", "1700")).reasonCode());
    assertEquals("temporal-duration-unsupported",
        map(Synthetic.nonEnumerated("8700623", "1", "ISO21090PQTIMEv1.0")).reasonCode());
    assertEquals("temporal-datatype-ambiguous",
        map(Synthetic.nonEnumerated("8700624", "1", "HL7TSv3").displayFormat("MM/DD/YYYY")).reasonCode());
  }

  @Test
  void preserveAnExistingClockAndRejectIncompatibleReadback() throws Exception {
    FakeCedar cedar = ApplierTest.cedar();
    ObjectNode seconds = ApplierTest.temporalUi("second").put("inputTimeFormat", "24h").put("timezoneEnabled", false);
    String id = cedar.seedLegacyField(ApplierTest.FIELDS, "7700621", "1.0.0", "bibo:published",
        JsonNodeFactory.instance.objectNode().put("temporalType", "xsd:time"), "@value", seconds);
    String xml = Synthetic.export(Synthetic.cde("7700621", "1").domain(clock()).xml());
    ImportPlan plan = ApplierTest.plan(cedar, Ledger.inMemory(), xml);
    assertEquals("existing-field-presentation-incompatible", ApplierTest.field(plan, "7700621", "1").reasonCode);
    DomainMapping mapping = map(clock());
    ObjectNode field = cedar.field(id).deepCopy();
    assertFalse(Applier.familyProblems(field, mapping).isEmpty());
    ObjectNode ui = ApplierTest.temporalUi("minute").put("inputTimeFormat", "24h").put("timezoneEnabled", false);
    field.set("_ui", ui);
    assertTrue(Applier.familyProblems(field, mapping).isEmpty());
    ui.put("timezoneEnabled", true);
    assertFalse(Applier.familyProblems(field, mapping).isEmpty());
    ui.put("timezoneEnabled", false).put("inputTimeFormat", "12h");
    assertFalse(Applier.familyProblems(field, mapping).isEmpty());
    ui.put("inputTimeFormat", "24h").remove("timezoneEnabled");
    assertFalse(Applier.familyProblems(field, mapping).isEmpty());
    assertTrue(Applier.familyProblems(field, map(clock().decimals(null))).isEmpty(),
        "An ordinary display preference should not override a compatible local choice");
  }
}
