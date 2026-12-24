package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.JsonNode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metadatacenter.cadsr.ingestor.direct.mapping.CodeIris;
import org.metadatacenter.cadsr.ingestor.direct.mapping.DomainMapper;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.model.CodedEntry;
import org.metadatacenter.cadsr.ingestor.direct.model.ConstraintKind;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.source.SourceValueDomain;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DomainMapperTest {

  private static final ImportOptions OPTIONS = ImportOptions.defaults();

  static SourceValueDomain domain(Synthetic.Domain domain) {
    String xml = Synthetic.export(Synthetic.cde("7000001", "1").domain(domain).xml());
    return Checks.present(CadsrXmlReader.readXml("synthetic.xml", xml).cdes().get(0).valueDomain(),
        "the value domain of the synthetic data element");
  }

  static DomainMapping map(Synthetic.Domain domain) {
    return new DomainMapper(OPTIONS).map(domain(domain));
  }

  static List<String> codes(DomainMapping mapping) {
    return mapping.entries().stream().filter(CodedEntry::member).map(CodedEntry::code).toList();
  }

  static JsonNode rules(DomainMapping mapping) {
    return Checks.present(mapping.rules(), "the rules of the mapping");
  }

  static JsonNode fieldUi(DomainMapping mapping) {
    return Checks.present(mapping.fieldUi(), "the field presentation of the mapping");
  }

  static JsonNode source(DomainMapping mapping) {
    return Checks.present(mapping.source(), "the source summary of the mapping");
  }

  static ConstraintKind kind(DomainMapping mapping) {
    return Checks.present(mapping.kind(), "the constraint kind of the mapping");
  }

  static Set<String> findingCodes(DomainMapping mapping) {
    return mapping.findings().stream().map(Finding::code).collect(Collectors.toSet());
  }

  @Test
  void leadingZerosAndExactCodesStayDistinct() {
    DomainMapping mapping = map(Synthetic.enumerated("8100001", "1")
        .pv("01", "First", "6100001").pv("1", "One", "6100002").pv("001", "Triple", "6100003"));
    assertTrue(mapping.isMapped());
    assertEquals(ConstraintKind.CODED, mapping.kind());
    assertEquals(List.of("01", "1", "001"), codes(mapping));
    Set<String> iris = mapping.entries().stream().map(CodedEntry::iri).collect(Collectors.toSet());
    assertEquals(3, iris.size());
    for (CodedEntry entry : mapping.entries()) {
      assertEquals(entry.code(), CodeIris.code(OPTIONS.codeNamespace(), "8100001", entry.iri()));
    }
    JsonNode values = rules(mapping).get("values");
    assertEquals("iri", rules(mapping).get("datatype").asText());
    assertEquals(3, values.size());
    assertEquals("LOCAL", values.get(0).get("sourceAcronym").asText());
    assertEquals("value", values.get(0).get("termType").asText());
    assertEquals("First", values.get(0).get("termLabel").asText());
  }

  @Test
  void duplicateLabelsKeepDistinctCodes() {
    DomainMapping mapping = map(Synthetic.enumerated("8100002", "1")
        .pv("A", "Unknown", "6200001").pv("B", "Unknown", "6200002"));
    assertTrue(mapping.isMapped());
    assertEquals(List.of("A", "B"), codes(mapping));
    assertTrue(findingCodes(mapping).contains("shared-label"));
  }

  @Test
  void distinctCodesWithOneMeaningStayDistinct() {
    DomainMapping mapping = map(Synthetic.enumerated("8100003", "1")
        .pv("Y", "Yes", "6300001").pv("YES", "Yes", "6300001"));
    assertTrue(mapping.isMapped());
    assertEquals(List.of("Y", "YES"), codes(mapping));
    assertTrue(findingCodes(mapping).contains("shared-meaning"));
  }

  @Test
  void valueWithoutConceptAndValueWithSeveralConcepts() {
    DomainMapping mapping = map(Synthetic.enumerated("8100004", "1")
        .pv("N", "None", "6400001", "1", null, null)
        .pv("S", "Spine, Whole", "6400002", "1", "C90001,C90002:C90003", null));
    assertTrue(mapping.isMapped());
    CodedEntry none = mapping.entries().get(0);
    CodedEntry compound = mapping.entries().get(1);
    assertEquals(List.of(), none.concepts());
    assertEquals(List.of("C90001", "C90002", "C90003"), compound.concepts());
    assertEquals("C90001,C90002:C90003", compound.conceptsRaw());
    // The answer is the code, never the first part of a compound concept.
    assertEquals("S", CodeIris.code(OPTIONS.codeNamespace(), "8100004", compound.iri()));
    assertFalse(compound.iri().contains("C90001"));
    assertEquals(1, none.legacyValueIds().size());
  }

  @Test
  void duplicateRowsOfOneMeaningMerge() {
    DomainMapping mapping = map(Synthetic.enumerated("8100005", "1")
        .pv("Other", "Other", "6500001").pv("Other", "Other", "6500001").pv("Ulna", "Ulna", "6500002"));
    assertTrue(mapping.isMapped());
    assertEquals(List.of("Other", "Ulna"), codes(mapping));
    assertTrue(findingCodes(mapping).contains("duplicate-rows-merged"));
  }

  @Test
  void aCurrentRowMergedBehindARetiredRowIsReported() {
    String warning = "current-duplicate-row-ignored";
    String ended = "12/31/2021 0:0:0";
    Synthetic.Domain retiredFirst = Synthetic.enumerated("8100012", "1")
        .pv("A", "Alpha", "6510001", "1", "C96510001", ended).pv("A", "Alpha", "6510001").pv("B", "Beta", "6510002");
    DomainMapping kept = map(retiredFirst);
    assertEquals(List.of("A", "B"), codes(kept));
    assertTrue(kept.entries().get(0).retired(), "The first row still decides");
    assertTrue(findingCodes(kept).contains(warning));

    DomainMapper excluding = new DomainMapper(OPTIONS.withIncludeRetiredCodes(false));
    DomainMapping excluded = excluding.map(domain(retiredFirst));
    assertEquals(List.of("B"), codes(excluded), "The diagnostic does not change membership");
    assertTrue(findingCodes(excluded).contains(warning));

    DomainMapping currentFirst = excluding.map(domain(Synthetic.enumerated("8100012", "1")
        .pv("A", "Alpha", "6510001").pv("A", "Alpha", "6510001", "1", "C96510001", ended)
        .pv("B", "Beta", "6510002")));
    assertEquals(List.of("A", "B"), codes(currentFirst));
    assertFalse(findingCodes(currentFirst).contains(warning));

    DomainMapping bothRetired = map(Synthetic.enumerated("8100012", "1")
        .pv("A", "Alpha", "6510001", "1", "C96510001", ended).pv("A", "Alpha", "6510001", "1", "C96510001", ended));
    assertFalse(findingCodes(bothRetired).contains(warning));
  }

  @Test
  void mergedRowsReportADifferentMeaningVersionOrConceptOrder() {
    String warning = "duplicate-rows-differ";
    DomainMapping versions = map(Synthetic.enumerated("8100013", "1")
        .pv("A", "Alpha", null, "1", null, null).pv("A", "Alpha", null, "2", null, null));
    assertEquals(List.of("A"), codes(versions));
    assertTrue(findingCodes(versions).contains(warning), "Without a meaning ID only the version tells them apart");

    Synthetic.Domain compound = Synthetic.enumerated("8100014", "1")
        .pv("A", "Alpha", "6520001", "1", "C11,C12", null).pv("A", "Alpha", "6520001", "1", "C11,C12", null);
    assertFalse(findingCodes(map(compound)).contains(warning), "Identical rows are not reported as different");
    String xml = Synthetic.export(Synthetic.cde("7000001", "1").domain(compound).xml()).replaceFirst("<VMPUBLICID>",
        "<MEANINGCONCEPTDISPLAYORDER>1, 0</MEANINGCONCEPTDISPLAYORDER><VMPUBLICID>");
    DomainMapping order = new DomainMapper(OPTIONS).map(Checks.present(
        CadsrXmlReader.readXml("synthetic.xml", xml).cdes().get(0).valueDomain(), "the compound value domain"));
    assertEquals(List.of("A"), codes(order));
    assertTrue(findingCodes(order).contains(warning));
  }

  @Test
  void aLabelTheReaderCouldNotDecodeIsReported(@TempDir Path dir) throws IOException {
    String xml = Synthetic.export(Synthetic.cde("7000001", "1").domain(Synthetic.enumerated("8100015", "1")
        .pv("A", "Caf\u00e9", "6530001").pv("B", "Beta", "6530002")).xml());
    Path file = dir.resolve("export.xml");
    // The declaration says UTF-8, but the accented letter is a single Latin-1 byte.
    Files.write(file, xml.getBytes(StandardCharsets.ISO_8859_1));
    CadsrXmlReader.ReadResult read = CadsrXmlReader.read(List.of(file));
    assertTrue(read.findings().isEmpty(), "The reader does not count malformed bytes");
    DomainMapping mapping = new DomainMapper(OPTIONS).map(
        Checks.present(read.cdes().get(0).valueDomain(), "the value domain with a damaged label"));
    assertTrue(mapping.isMapped());
    assertEquals("Caf\uFFFD", mapping.entries().get(0).label());
    List<Finding> reported = mapping.findings().stream()
        .filter(f -> f.code().equals("label-altered-by-reader")).toList();
    assertEquals(1, reported.size());
    assertEquals(Finding.Severity.WARNING, reported.get(0).severity());
    assertTrue(reported.get(0).detail().contains("code 'A'"));
  }

  /** Records current behavior. Whether any of these codes means missing data is an open policy decision. */
  @Test
  void codesThatLookLikeMissingDataStayOrdinaryAnswers() {
    List<String> literals = List.of("NULL", "N/A", ".", "-9", "999");
    Synthetic.Domain source = Synthetic.enumerated("8100016", "1");
    for (int i = 0; i < literals.size(); i++) {
      source.pv(literals.get(i), "Meaning " + i, String.valueOf(6540001 + i));
    }
    DomainMapping mapping = map(source);
    assertTrue(mapping.isMapped());
    assertEquals(literals, codes(mapping));

    assertEquals("empty-code", map(Synthetic.enumerated("8100017", "1").pv("", "Empty", "6550001")).reasonCode());
    DomainMapping blank = map(Synthetic.enumerated("8100017", "1").pv("  ", "Blank", "6550001"));
    assertEquals(List.of("  "), codes(blank));
    assertTrue(findingCodes(blank).contains("code-has-surrounding-whitespace"));
  }

  @Test
  void oneCodeWithTwoMeaningsIsRefused() {
    DomainMapping mapping = map(Synthetic.enumerated("8100006", "1")
        .pv("X", "First meaning", "6600001").pv("X", "Second meaning", "6600002"));
    assertFalse(mapping.isMapped());
    assertEquals("ambiguous-code", mapping.reasonCode());
    assertNull(mapping.rules());
  }

  @Test
  void retiredCodesAreKeptByDefaultAndExcludedOnRequest() {
    Synthetic.Domain source = Synthetic.enumerated("8100007", "1")
        .pv("CUR", "Current", "6700001")
        .pv("OLD", "Retired", "6700002", "1", "C96700002", "12/31/2021 0:0:0");
    DomainMapping kept = map(source);
    assertEquals(List.of("CUR", "OLD"), codes(kept));
    assertTrue(findingCodes(kept).contains("retired-codes-kept"));

    DomainMapping excluded = new DomainMapper(OPTIONS.withIncludeRetiredCodes(false)).map(domain(source));
    assertEquals(List.of("CUR"), codes(excluded));
    assertEquals(2, excluded.entries().size(), "The retired code stays in the crosswalk");
    assertTrue(excluded.entries().get(1).retired());
    assertFalse(excluded.entries().get(1).member());
    assertNotEquals(kept.ruleDigest(), excluded.ruleDigest());
    assertTrue(findingCodes(excluded).contains("retired-codes-excluded"));
  }

  @Test
  void onlyRetiredCodesWithExclusionIsRefusedRatherThanEmpty() {
    Synthetic.Domain source = Synthetic.enumerated("8100008", "1")
        .pv("OLD", "Retired", "6800001", "1", null, "1/1/2020 0:0:0");
    DomainMapping mapping = new DomainMapper(OPTIONS.withIncludeRetiredCodes(false)).map(domain(source));
    assertFalse(mapping.isMapped());
    assertEquals("no-current-codes", mapping.reasonCode());
  }

  @Test
  void emptyEnumerationIsRefused() {
    DomainMapping mapping = map(Synthetic.enumerated("8100009", "1"));
    assertFalse(mapping.isMapped());
    assertEquals("empty-enumeration", mapping.reasonCode());
  }

  @Test
  void listsAboveTheOldThresholdAndLargeListsAreExplicit() {
    Synthetic.Domain source = Synthetic.enumerated("8100010", "1");
    for (int i = 0; i < 1500; i++) {
      source.pv(String.format("%04d", i), "Value " + i, String.valueOf(6900000 + i));
    }
    DomainMapping mapping = map(source);
    assertTrue(mapping.isMapped());
    assertEquals(1500, rules(mapping).get("values").size());
    assertEquals("0000", mapping.entries().get(0).code());
    assertTrue(findingCodes(mapping).contains("large-list"));
  }

  @Test
  void digestIgnoresValueOrderButNotLabels() {
    DomainMapping ab = map(Synthetic.enumerated("8100011", "1").pv("A", "Alpha", "1").pv("B", "Beta", "2"));
    DomainMapping ba = map(Synthetic.enumerated("8100011", "1").pv("B", "Beta", "2").pv("A", "Alpha", "1"));
    DomainMapping relabeled = map(Synthetic.enumerated("8100011", "1").pv("A", "Alpha!", "1").pv("B", "Beta", "2"));
    assertEquals(ab.ruleDigest(), ba.ruleDigest());
    assertNotEquals(ab.ruleDigest(), relabeled.ruleDigest());
    assertEquals(ab.entries().get(0).iri(), relabeled.entries().get(0).iri(), "A label change keeps the answer IRI");
  }

  @Test
  void stringLengthsMap() {
    DomainMapping mapping = map(Synthetic.nonEnumerated("8200001", "1", "CHARACTER").lengths("2", "35"));
    assertTrue(mapping.isMapped());
    assertEquals(ConstraintKind.STRING, mapping.kind());
    assertEquals("xsd:string", rules(mapping).get("datatype").asText());
    assertEquals(2, rules(mapping).get("minLength").asInt());
    assertEquals(35, rules(mapping).get("maxLength").asInt());
  }

  @Test
  void stringPatternIsNeverInvented() {
    DomainMapping mapping = map(Synthetic.nonEnumerated("8200002", "1", "java.lang.String")
        .lengths(null, "11").displayFormat("999-99-9999"));
    assertTrue(mapping.isMapped());
    assertFalse(rules(mapping).has("regex"));
    assertTrue(findingCodes(mapping).contains("display-format-not-enforced"));
  }

  @Test
  void inconsistentLengthsAreRefused() {
    DomainMapping mapping = map(Synthetic.nonEnumerated("8200003", "1", "CHARACTER").lengths("9", "3"));
    assertFalse(mapping.isMapped());
    assertEquals("inconsistent-length", mapping.reasonCode());
  }

  @Test
  void numericBoundsPrecisionAndUnitMap() {
    DomainMapping mapping = map(Synthetic.nonEnumerated("8300001", "1", "NUMBER")
        .range("0", "100.0").decimals("1").unit("%"));
    assertTrue(mapping.isMapped());
    assertEquals(ConstraintKind.NUMERIC, mapping.kind());
    assertEquals("xsd:float", rules(mapping).get("datatype").asText());
    assertEquals(0, new BigDecimal("0").compareTo(rules(mapping).get("minValue").decimalValue()));
    assertEquals(0, new BigDecimal("100").compareTo(rules(mapping).get("maxValue").decimalValue()));
    assertEquals(1, rules(mapping).get("decimalPlaces").asInt());
    assertEquals("%", rules(mapping).get("unit").asText());
  }

  @Test
  void numericBoundSpellingDoesNotChangeTheDigest() {
    DomainMapping a = map(Synthetic.nonEnumerated("8300002", "1", "NUMBER").range("0", "100"));
    DomainMapping b = map(Synthetic.nonEnumerated("8300002", "1", "NUMBER").range("0.00", "1E+2"));
    assertEquals(a.ruleDigest(), b.ruleDigest());
  }

  @Test
  void integerTypesRefuseFractionalAndOutOfRangeBounds() {
    assertEquals("invalid-bound",
        map(Synthetic.nonEnumerated("8300003", "1", "java.lang.Integer").range("0.5", "10")).reasonCode());
    assertEquals("invalid-bound",
        map(Synthetic.nonEnumerated("8300004", "1", "java.lang.Short").range("0", "70000")).reasonCode());
    assertEquals("inconsistent-range",
        map(Synthetic.nonEnumerated("8300005", "1", "java.lang.Long").range("10", "1")).reasonCode());
  }

  @Test
  void impliedBoundsFollowTheLegacyImporter() {
    DomainMapping octet = map(Synthetic.nonEnumerated("8300006", "1", "UMLOctetv1.0"));
    assertEquals("xsd:int", rules(octet).get("datatype").asText());
    assertEquals(0, rules(octet).get("minValue").asInt());
    assertEquals(255, rules(octet).get("maxValue").asInt());
    DomainMapping integer = map(Synthetic.nonEnumerated("8300007", "1", "java.lang.Integer").decimals("2"));
    assertFalse(rules(integer).has("decimalPlaces"));
    assertTrue(findingCodes(integer).contains("decimal-places-ignored"));
  }

  @Test
  void bulkExportNonEnumeratedSpellingPreservesRulesAndRefusals() {
    for (String datatype : List.of("CHARACTER", "NUMBER", "DATE")) {
      DomainMapping original = map(Synthetic.nonEnumerated("8300088", "1", datatype));
      DomainMapping bulk = map(new Synthetic.Domain("8300088", "1", "Non-enumerated", datatype));
      assertEquals(original.isMapped(), bulk.isMapped());
      assertEquals(original.kind(), bulk.kind());
      assertEquals(original.ruleDigest(), bulk.ruleDigest());
      assertEquals(original.reasonCode(), bulk.reasonCode());
    }
    assertEquals("unknown-value-domain-type",
        map(new Synthetic.Domain("8300088", "1", "Non-enumeration", "CHARACTER")).reasonCode());
  }

  @Test
  void unsupportedFamiliesAreRefusedWithReasons() {
    List<String> reasons = new ArrayList<>();
    reasons.add(map(Synthetic.nonEnumerated("8400001", "1", "java.util.Date")).reasonCode());
    reasons.add(map(Synthetic.nonEnumerated("8400002", "1", "BOOLEAN")).reasonCode());
    reasons.add(map(Synthetic.nonEnumerated("8400003", "1", "UMLUriv1.0")).reasonCode());
    reasons.add(map(Synthetic.nonEnumerated("8400004", "1", "HL7INTPOSv3")).reasonCode());
    reasons.add(map(Synthetic.nonEnumerated("8400005", "1", "binary")).reasonCode());
    assertEquals(List.of("temporal-datatype-ambiguous", "boolean-binding-unsupported", "uri-binding-unsupported",
        "datatype-not-mapped", "datatype-not-mapped"), reasons);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Temporal

  private static DomainMapping temporal(String datatype, @Nullable String displayFormat) {
    return map(Synthetic.nonEnumerated("8600001", "1", datatype).displayFormat(displayFormat));
  }

  @Test
  void eachFaithfulTemporalDatatypeBecomesADefinitionWithExactlyItsDatatype() {
    Map<String, String> expected = Map.of("DATE", "xsd:date", "TIME", "xsd:time", "DATE/TIME", "xsd:dateTime",
        "DATETIME", "xsd:dateTime", "xsd:dateTime", "xsd:dateTime", "java.sql.Timestamp", "xsd:dateTime");
    expected.forEach((datatype, type) -> {
      DomainMapping mapping = temporal(datatype, null);
      assertTrue(mapping.isMapped(), datatype);
      assertEquals(ConstraintKind.TEMPORAL, mapping.kind());
      assertEquals("temporal-field", kind(mapping).fieldType());
      assertEquals(1, rules(mapping).size(), "Only the datatype: " + mapping.rules());
      assertEquals(type, rules(mapping).get("datatype").asText());
      assertEquals(datatype, source(mapping).get("datatype").asText(), "The source datatype stays in the report");
      assertTrue(mapping.entries().isEmpty());
    });
  }

  @Test
  void aNewFieldsPresentationFollowsTheFullPrecisionOfItsType() {
    JsonNode date = fieldUi(temporal("DATE", null));
    assertEquals("day", date.get("temporalGranularity").asText());
    assertFalse(date.has("inputTimeFormat"), "A date has no clock");
    assertFalse(date.has("timezoneEnabled"));
    for (String datatype : List.of("TIME", "DATETIME")) {
      JsonNode ui = fieldUi(temporal(datatype, null));
      assertEquals("second", ui.get("temporalGranularity").asText());
      assertEquals("24h", ui.get("inputTimeFormat").asText());
      assertFalse(ui.get("timezoneEnabled").asBoolean(true));
    }
  }

  @Test
  void aDisplayFormatSelectsPresentationButNeverTheRules() {
    DomainMapping day = temporal("DATE", "MM/DD/YYYY");
    assertEquals("day", fieldUi(day).get("temporalGranularity").asText());
    assertFalse(findingCodes(day).contains("temporal-precision-reduced"));
    assertTrue(findingCodes(day).contains("display-format-not-enforced"));
    assertEquals("MM/DD/YYYY", source(day).get("displayFormat").asText());

    DomainMapping year = temporal("DATE", "YYYY");
    assertTrue(year.isMapped());
    assertEquals("year", fieldUi(year).get("temporalGranularity").asText());
    assertTrue(findingCodes(year).contains("temporal-precision-reduced"), "Reduced precision is reported");
    assertEquals("xsd:date", rules(year).get("datatype").asText(), "The format never changes the datatype");

    DomainMapping clock = temporal("TIME", "TIME (HR(24):MN)");
    assertEquals("minute", fieldUi(clock).get("temporalGranularity").asText());
    assertEquals("24h", fieldUi(clock).get("inputTimeFormat").asText());
    assertTrue(findingCodes(clock).contains("temporal-precision-reduced"));
    assertEquals("second", fieldUi(temporal("TIME", "hh:mm:ss")).get("temporalGranularity").asText());

    // Presentation is field-local, so it leaves the shared definition and its digest alone.
    assertEquals(temporal("DATE", null).ruleDigest(), year.ruleDigest());
    assertEquals(day.ruleDigest(), year.ruleDigest());
    assertNotEquals(temporal("DATE", null).ruleDigest(), temporal("DATETIME", null).ruleDigest());
    assertNotEquals(temporal("TIME", null).ruleDigest(), temporal("DATETIME", null).ruleDigest());
  }

  @Test
  void aDisplayFormatOfAnotherTemporalTypeIsRefusedRatherThanCoerced() {
    assertEquals("temporal-display-format-incompatible", temporal("DATE", "hh:mm").reasonCode());
    assertEquals("temporal-display-format-incompatible", temporal("TIME", "YYYY-MM-DD").reasonCode());
    assertEquals("temporal-display-format-incompatible", temporal("DATE/TIME", "MM/DD/YYYY").reasonCode(),
        "A date-only format would drop the time of a date and time");
    assertEquals("temporal-display-format-incompatible", temporal("DATETIME", "hh:mm").reasonCode());
  }

  @Test
  void anUnrecognizedDisplayFormatCannotSilentlyGainPrecision() {
    for (String datatype : List.of("DATE", "TIME", "DATETIME")) {
      DomainMapping mapping = temporal(datatype, "an unknown format");
      assertFalse(mapping.isMapped(), datatype);
      assertEquals("temporal-display-format-unrecognized", mapping.reasonCode());
    }
    for (String format : List.of("hh:mm:rr", "hh:mm:ss:rr")) {
      assertEquals("temporal-display-format-unrecognized", temporal("TIME", format).reasonCode());
    }
    for (String format : List.of("DD/MON/YYYY", "YYYYMMDD")) {
      assertEquals("day", fieldUi(temporal("DATE", format)).get("temporalGranularity").asText());
    }
  }

  @Test
  void ambiguousDurationAndIntervalDatatypesAreRefusedWithTheirOwnReasons() {
    for (String datatype : List.of("java.util.Date", "HL7TSv3", "ISO21090TSv1.0", "ISO21090TSDATFLv1.0",
        "ISO21090TSDTTIv1.0", "HL7TSDATETIMEv3")) {
      DomainMapping mapping = temporal(datatype, null);
      assertFalse(mapping.isMapped(), datatype);
      assertEquals("temporal-datatype-ambiguous", mapping.reasonCode(), datatype);
      assertNull(mapping.rules());
    }
    for (String datatype : List.of("ISO21090PQTIMEv1.0", "HL7PQTIMEv3", "HL7URGPQTIMEv3")) {
      assertEquals("temporal-duration-unsupported", temporal(datatype, null).reasonCode(), datatype);
    }
    for (String datatype : List.of("HL7IVLTSDATEv3", "HL7IVLTSDATETIMEv3", "HL7IVLEXPRTSDATETIME")) {
      assertEquals("temporal-interval-unsupported", temporal(datatype, null).reasonCode(), datatype);
    }
  }

  @Test
  void temporalDatatypesMatchOnlyTheirExactSpelling() {
    for (String datatype : List.of("date", "Date", "time", "xsd:datetime", "XSD:DATETIME", "DateTime")) {
      DomainMapping mapping = temporal(datatype, null);
      assertFalse(mapping.isMapped(), datatype);
      assertEquals("datatype-not-mapped", mapping.reasonCode(), datatype);
    }
  }

  @Test
  void rangesUnitsAndPrecisionRefuseATemporalDomainButLengthsAreOnlyReported() {
    assertEquals("temporal-range-unsupported",
        map(Synthetic.nonEnumerated("8600002", "1", "DATE").range("01/01/1900", null)).reasonCode());
    assertEquals("temporal-range-unsupported",
        map(Synthetic.nonEnumerated("8600003", "1", "TIME").range(null, "23:59")).reasonCode());
    assertEquals("temporal-quantity-unsupported",
        map(Synthetic.nonEnumerated("8600004", "1", "TIME").unit("minutes")).reasonCode());
    assertEquals("temporal-quantity-unsupported",
        map(Synthetic.nonEnumerated("8600005", "1", "DATETIME").decimals("2")).reasonCode());
    DomainMapping lengths = map(Synthetic.nonEnumerated("8600006", "1", "DATE").lengths("1", "8"));
    assertTrue(lengths.isMapped());
    assertEquals(1, rules(lengths).size());
    assertTrue(findingCodes(lengths).contains("length-not-enforced-for-temporal"));
    assertEquals("8", source(lengths).get("maximumLength").asText());
  }

  @Test
  void earlierOutcomesOfTemporalSpellingsInOtherFamiliesAreUnchanged() {
    // An enumerated date list stays coded, SAS dates stay integers and a date-shaped string stays a string.
    DomainMapping coded = map(Synthetic.enumerated("8600007", "1").datatype("DATE")
        .pv("2020-01-01", "New Year", "6860001"));
    assertEquals(ConstraintKind.CODED, coded.kind());
    assertNull(coded.fieldUi());
    DomainMapping sas = map(Synthetic.nonEnumerated("8600008", "1", "SAS Date"));
    assertEquals(ConstraintKind.NUMERIC, sas.kind());
    assertEquals("xsd:int", rules(sas).get("datatype").asText());
    DomainMapping string = map(Synthetic.nonEnumerated("8600009", "1", "Date Alpha DVG"));
    assertEquals(ConstraintKind.STRING, string.kind());
    assertNull(string.source(), "Other kinds keep their earlier plan shape");
  }

  @Test
  void enumeratedDomainIsCodedWhateverItsStorageType() {
    DomainMapping mapping = map(Synthetic.enumerated("8400006", "1").datatype("NUMBER")
        .pv("1", "Male", "6010001").pv("2", "Female", "6010002"));
    assertTrue(mapping.isMapped());
    assertEquals(ConstraintKind.CODED, mapping.kind());
  }
}
