package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.model.ConstraintKind;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metadatacenter.cadsr.ingestor.direct.DomainMapperTest.findingCodes;
import static org.metadatacenter.cadsr.ingestor.direct.DomainMapperTest.map;
import static org.metadatacenter.cadsr.ingestor.direct.DomainMapperTest.rules;
import static org.metadatacenter.cadsr.ingestor.direct.DomainMapperTest.source;

class BulkScalarTest {

  private static Synthetic.Domain scalar(String datatype) {
    return new Synthetic.Domain("8600001", "1", "Non-enumerated", datatype);
  }

  @Test
  void sasCharacterCanHoldMoreThanOneCharacter() {
    var mapping = map(scalar("SAS Char").lengths("2", "2000"));
    assertEquals(ConstraintKind.STRING, mapping.kind());
    assertEquals("xsd:string", rules(mapping).path("datatype").asText());
    assertEquals(2, rules(mapping).path("minLength").asInt());
    assertEquals(2000, rules(mapping).path("maxLength").asInt());
    assertEquals("SAS Char", source(mapping).path("datatype").asText());
    assertFalse(rules(map(scalar("SAS Char"))).has("maxLength"));
    assertEquals("inconsistent-length", map(scalar("SAS Char").lengths("200", "1")).reasonCode());
  }

  @Test
  void floatingPointKeepsBoundsPrecisionAndPresentationSeparate() {
    var mapping = map(scalar("Floating-point").range(".001", "45.7").decimals("3").lengths("1", null));
    assertEquals(ConstraintKind.NUMERIC, mapping.kind());
    assertEquals("xsd:float", rules(mapping).path("datatype").asText());
    assertEquals(new BigDecimal("0.001"), rules(mapping).path("minValue").decimalValue());
    assertEquals(new BigDecimal("45.7"), rules(mapping).path("maxValue").decimalValue());
    assertEquals(3, rules(mapping).path("decimalPlaces").asInt());
    assertEquals(".001", source(mapping).path("minimumValue").asText());
    assertEquals("1", source(mapping).path("minimumLength").asText());

    var formatted = map(scalar("Floating-point").displayFormat("9999.99").decimals("2"));
    assertTrue(findingCodes(formatted).contains("display-format-not-enforced"));
    assertEquals("9999.99", source(formatted).path("displayFormat").asText());
    assertEquals(2, rules(formatted).path("decimalPlaces").asInt());
    assertFalse(rules(formatted).has("maxValue"));
    assertEquals("inconsistent-range", map(scalar("Floating-point").range("4", "1")).reasonCode());
    assertEquals("invalid-precision", map(scalar("Floating-point").decimals("-1")).reasonCode());
  }

  @Test
  void unsupportedFacetsDoNotWidenAScalar() {
    for (var domain : List.of(scalar("SAS Char").range("5", null), scalar("SAS Char").range(null, "8"),
        scalar("SAS Char").unit("ml"), scalar("SAS Char").decimals("2"))) {
      assertEquals("string-quantity-unsupported", map(domain).reasonCode());
    }
    for (var domain : List.of(scalar("Floating-point").lengths(null, "25"),
        scalar("Floating-point").lengths("2", null), scalar("Floating-point").lengths("0", "0"))) {
      assertEquals("numeric-length-unsupported", map(domain).reasonCode());
      assertNull(map(domain).rules());
    }
    assertTrue(map(scalar("Floating-point").lengths("0", null)).isMapped());
    for (String type : List.of("SAS Char", "Floating-point")) {
      assertEquals("scalar-permissible-values", map(scalar(type).pv("1", "Yes", "1")).reasonCode());
      assertEquals(ConstraintKind.CODED, map(Synthetic.enumerated("8600002", "1").datatype(type)
          .pv("1", "Yes", "1")).kind());
    }
    for (String type : List.of("sas char", "SAS Character", "Floating point", "Floating-point array")) {
      assertEquals("datatype-not-mapped", map(scalar(type).name("Float")).reasonCode());
    }
  }

  @Test
  void externalEnumerationStaysBlockedWithOrWithoutFallbacks() {
    var domain = new Synthetic.Domain("8600003", "1", "Enumerated by Reference", "SAS Char");
    assertEquals("external-enumeration-unresolved", map(domain).reasonCode());
    var partial = map(domain.pv("https://example.org/catalog", "Code list", "1").pv("NA", "Unknown", "2"));
    assertEquals("external-enumeration-unresolved", partial.reasonCode());
    assertNull(partial.rules());
    assertTrue(partial.entries().isEmpty());
  }

  @Test
  void newFieldsBindExactNumericAndTextRulesAndReplayCleanly() throws Exception {
    var cedar = ApplierTest.cedar();
    var ledger = Ledger.inMemory();
    String xml = Synthetic.export(
        Synthetic.cde("7600001", "1").domain(scalar("Floating-point").unit("ml").range(".001", "4")
            .decimals("3")).xml(),
        Synthetic.cde("7600002", "1").domain(Synthetic.nonEnumerated("8600002", "1", "SAS Char")
            .lengths(null, "2000")).xml());
    var first = ApplierTest.plan(cedar, ledger, xml);
    var result = ApplierTest.apply(cedar, ledger, first);
    assertEquals(0, result.failures(), result.report().toPrettyString());
    var number = ApplierTest.fieldFor(cedar, "7600001", "1.0.0").path("_valueConstraints");
    assertEquals("xsd:float", number.path("numberType").asText());
    assertEquals("ml", number.path("unitOfMeasure").asText());
    assertEquals(3, number.path("decimalPlace").asInt());
    assertEquals(new BigDecimal("0.001"), number.path("minValue").decimalValue());
    assertEquals(4, number.path("maxValue").asInt());
    assertEquals(2000, ApplierTest.fieldFor(cedar, "7600002", "1.0.0").at("/_valueConstraints/maxLength").asInt());
    assertEquals(0, ApplierTest.plan(cedar, ledger, xml).pendingWrites());
  }
}
