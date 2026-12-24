package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.mapping.RuleComparator;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.metadatacenter.cadsr.ingestor.direct.DomainMapperTest.map;
import static org.metadatacenter.cadsr.ingestor.direct.mapping.RuleComparator.*;
import static org.metadatacenter.cadsr.ingestor.direct.mapping.RuleComparator.Verdict.*;

class RuleComparatorTest {
  private static ObjectNode rules() {
    return JsonNodeFactory.instance.objectNode();
  }

  @Test void textLengthsAndRemovalOfPatternsHaveIndependentEffects() {
    var text = map(Synthetic.nonEnumerated("8200001", "1", "CHARACTER").lengths("2", "35"));
    var current = rules().put("minLength", 2).put("maxLength", "35.00");
    assertEquals(SAME, compare(current, text).verdict());
    assertTrue(verifyProjection(current, text).isEmpty());
    assertEquals(NARROWED, compare(null, text).verdict());
    assertEquals(NARROWED, compare(rules().putNull("maxLength"), text).verdict());
    assertEquals(NARROWED, compare(current.deepCopy().put("minLength", 1).put("maxLength", 36), text).verdict());
    assertEquals(WIDENED, compare(current.deepCopy().put("minLength", 3).put("maxLength", 34), text).verdict());
    assertEquals(CHANGED, compare(current.deepCopy().put("minLength", 1).put("maxLength", 34), text).verdict());
    current.put("regex", "^abc$");
    assertTrue(compare(current, text).blocksWithoutOverride());
    assertEquals(1, verifyProjection(current, text).size());
    current.put("numberType", "xsd:int");
    assertEquals(CHANGED, compare(current, text).verdict());
    var unconstrained = map(Synthetic.nonEnumerated("8200002", "1", "CHARACTER"));
    assertEquals(WIDENED, compare(rules().put("minLength", 5), unconstrained).verdict());
  }

  @Test void numericTypeUnitsScaleAndBoundsMustAgreeAfterBinding() {
    var number = map(Synthetic.nonEnumerated("8300001", "1", "NUMBER")
        .range("0", "100").unit("mg").decimals("2"));
    var current = rules().put("numberType", DomainMapperTest.rules(number).path("datatype").asText())
        .put("minValue", "0.00").put("maxValue", 100).put("unitOfMeasure", "mg").put("decimalPlace", 2);
    assertEquals(SAME, compare(current, number).verdict());
    assertTrue(verifyProjection(current, number).isEmpty());
    assertEquals(CHANGED, compare(current.deepCopy().put("minLength", 4), number).verdict());
    assertEquals(NARROWED, compare(current.deepCopy().put("decimalPlace", 3), number).verdict());
    assertEquals(WIDENED, compare(current.deepCopy().put("decimalPlace", 1), number).verdict());
    assertEquals(CHANGED, compare(current.deepCopy().put("unitOfMeasure", "g"), number).verdict());
    assertEquals(CHANGED, compare(current.deepCopy().put("numberType", "xsd:byte"), number).verdict());
    var untyped = current.deepCopy();
    untyped.remove("numberType");
    assertEquals(NARROWED, compare(untyped, number).verdict(), "An omitted type is not a proof");
    assertEquals(5, verifyProjection(rules(), number).size());
    assertFalse(verifyProjection(null, number).isEmpty());
    assertFalse(verifyProjection(current.put("minValue", "invalid"), number).isEmpty());
  }

  private static ObjectNode classes(DomainMapping codes, int count) {
    ObjectNode node = rules();
    var classes = node.putArray("classes");
    codes.entries().stream().limit(count).forEach(entry ->
        classes.addObject().put("uri", entry.iri()).put("label", entry.label()));
    return node;
  }

  @Test void explicitMembersAndLabelsAreCheckedSeparately() {
    var codes = map(ApplierTest.smoking("1"));
    var all = classes(codes, 3);
    assertEquals(SAME, compare(all, codes).verdict());
    assertTrue(verifyProjection(all, codes).isEmpty());
    assertEquals(NARROWED, compare(classes(codes, 0), codes).verdict());
    assertEquals(NARROWED, compare(rules(), codes).verdict());
    assertEquals(CHANGED, compare(rules().put("regex", ".*"), codes).verdict());
    var subset = classes(codes, 2);
    assertEquals(WIDENED, compare(subset, codes).verdict());
    assertFalse(verifyProjection(subset, codes).isEmpty());
    subset.withArray("classes").addObject().put("uri", "urn:extra");
    assertEquals(CHANGED, compare(subset, codes).verdict());
    all.withArray("classes").addObject().put("uri", "urn:extra");
    assertEquals(NARROWED, compare(all, codes).verdict());
    var renamed = classes(codes, 3);
    ((ObjectNode) renamed.at("/classes/0")).put("label", "different");
    assertEquals(SAME, compare(renamed, codes).verdict());
    assertEquals(1, verifyProjection(renamed, codes).size());
    var legacy = rules();
    for (var entry : codes.entries()) {
      legacy.withArray("classes").addObject().put("uri", "urn:old:" + entry.code()).put("prefLabel", entry.code());
    }
    assertEquals(SAME, compare(legacy, codes).verdict());
  }

  private static void assertReview(String expected, ObjectNode current, DomainMapping mapping) {
    var reasons = reviewReasons(current, mapping);
    assertEquals(1, reasons.size(), reasons.toString());
    assertTrue(reasons.get(0).contains(expected), reasons.toString());
  }

  @Test void answersKeepTheirMeaningOnlyWithTheSameIdentifierAndLabel() {
    var codes = map(ApplierTest.smoking("1"));
    var entry = codes.entries().get(0);
    assertTrue(reviewReasons(null, codes).isEmpty());
    assertTrue(reviewReasons(rules(), codes).isEmpty());
    assertTrue(reviewReasons(classes(codes, 2), codes).isEmpty(), "Added answers belong to the verdict");
    var proved = classes(codes, 3);
    var row = (ObjectNode) proved.at("/classes/0");
    for (String preferred : List.of(entry.code(), entry.label())) {
      row.put("prefLabel", preferred);
      assertTrue(reviewReasons(proved, codes).isEmpty(), preferred);
    }
    row.put("prefLabel", "Local wording");
    assertReview("labels would change", proved, codes);
    row.remove("prefLabel");
    row.put("label", "Never Smoker");
    assertEquals(SAME, compare(proved, codes).verdict());
    assertReview("labels would change", proved, codes);
    row.remove("label");
    assertReview("labels would change", proved, codes);

    // A row that repeats an identifier with another label cannot hide behind the matching row.
    var repeated = classes(codes, 3);
    repeated.withArray("classes").addObject().put("uri", entry.iri()).put("label", "Other meaning");
    assertReview("labels would change", repeated, codes);

    // The label agrees as well, but the identifier of the recorded answer does not.
    var legacy = rules();
    legacy.withArray("classes").addObject().put("uri", "urn:old:01").put("prefLabel", entry.code())
        .put("label", entry.label());
    assertReview("different identifiers", legacy, codes);
  }

  @Test void rulesOutsideTheComparisonNeedReview() {
    var codes = map(ApplierTest.smoking("1"));
    var text = map(Synthetic.nonEnumerated("8200001", "1", "CHARACTER").lengths("2", "35"));
    for (String key : List.of("actions", "exclusions", "exclude", "values", "futureRule")) {
      var coded = classes(codes, 3);
      coded.putArray(key);
      assertTrue(reviewReasons(coded, codes).isEmpty(), key);
      coded.withArray(key).addObject().put("termUri", codes.entries().get(0).iri());
      assertEquals(SAME, compare(coded, codes).verdict());
      assertReview(key, coded, codes);
      var string = rules().put("minLength", 2).put("maxLength", 35);
      string.putArray(key).add("urn:term");
      assertReview(key, string, text);
    }
    var literals = classes(codes, 3);
    literals.putArray("literals").addObject().put("label", "Other");
    assertReview("literals", literals, codes);
    assertTrue(reviewReasons(classes(codes, 3).put("includeInactive", false), codes).isEmpty());
    assertReview("includeInactive", classes(codes, 3).put("includeInactive", true), codes);
  }

  @Test void aDefaultMustRemainAProvedAnswer() {
    var codes = map(ApplierTest.smoking("1"));
    var entry = codes.entries().get(0);
    var coded = classes(codes, 3);
    var preset = coded.putObject("defaultValue").put("termUri", entry.iri()).put("rdfs:label", entry.label());
    assertTrue(reviewReasons(coded, codes).isEmpty());
    preset.put("rdfs:label", "Other meaning");
    assertReview("default", coded, codes);
    preset.remove("rdfs:label");
    assertReview("default", coded, codes);
    preset.put("termUri", "urn:old:01").put("rdfs:label", entry.label());
    assertReview("default", coded, codes);
    assertTrue(reviewReasons(coded.put("defaultValue", ""), codes).isEmpty());
    assertTrue(reviewReasons(coded.putNull("defaultValue"), codes).isEmpty());
    assertReview("default", coded.put("defaultValue", entry.code()), codes);

    var text = map(Synthetic.nonEnumerated("8200001", "1", "CHARACTER").lengths("2", "35"));
    var literal = rules().put("minLength", 2).put("maxLength", 35).put("defaultValue", "none");
    assertTrue(reviewReasons(literal, text).isEmpty());
    assertTrue(reviewReasons(literal.put("maxLength", 10), text).isEmpty(), "A superset accepts the default");
    assertReview("default", literal.put("maxLength", 40), text);
  }

  @Test void onlyTheLegacyValueSetOfTheSameDomainVersionIsADocumentedSource() {
    var codes = map(ApplierTest.smoking("1"));
    String base = "https://cadsr.nci.nih.gov/metadata/CADSR-VS/";
    var documented = rules();
    var valueSet = documented.putArray("valueSets").addObject().put("vsCollection", "CADSR-VS")
        .put("uri", base + "VD8500001v1");
    assertEquals(UNVERIFIABLE, compare(documented, codes).verdict());
    assertTrue(reviewReasons(documented, codes).isEmpty());
    valueSet.put("uri", "https://example.org/metadata/CADSR-VS/VD8500001v1");
    assertFalse(RuleComparator.reviewReasons(documented, codes).isEmpty());
    valueSet.put("uri", base + "VD8500001v1").putObject("version").put("id", "old");
    assertFalse(RuleComparator.reviewReasons(documented, codes).isEmpty());
    valueSet.remove("version");
    for (String other : List.of("VD8500001v2", "VD8500002v1", "VD18500001v1", "77d61de2")) {
      valueSet.put("uri", base + other);
      assertReview("not exactly the legacy value set", documented, codes);
    }
    valueSet.put("uri", base + "VD8500001v1").put("vsCollection", "CEDARVS");
    assertReview("not exactly the legacy value set", documented, codes);
    valueSet.remove("vsCollection");
    assertReview("not exactly the legacy value set", documented, codes);
    valueSet.put("vsCollection", "CADSR-VS").putArray("exclusions").add("urn:term");
    assertReview("excludes terms", documented, codes);
    valueSet.remove("exclusions");
    documented.set("classes", classes(codes, 1).get("classes"));
    assertReview("beside its value set", documented, codes);
    documented.remove("classes");
    documented.withArray("valueSets").add(valueSet.deepCopy());
    assertReview("not exactly the legacy value set", documented, codes);
    for (String source : List.of("ontologies", "branches")) {
      var external = rules();
      external.putArray(source).addObject().put("acronym", "SYNTH");
      assertReview(source, external, codes);
    }
  }

  @Test void temporalBindingsProveTheExactProjectedTypeForEachDatatype() {
    for (var datatype : List.of("DATE", "TIME", "DATETIME")) {
      var temporal = map(Synthetic.nonEnumerated("8600101", "1", datatype));
      var type = DomainMapperTest.rules(temporal).path("datatype").asText();
      var stored = rules().put("requiredValue", true).put("temporalType", type);
      assertTrue(verifyProjection(stored, temporal).isEmpty(), datatype);
      assertEquals(SAME, compare(stored, temporal).verdict());
      assertEquals(NARROWED, compare(rules().put("requiredValue", false), temporal).verdict());
      // The type is compared exactly, including case.
      var otherCase = rules().put("temporalType", type.toUpperCase());
      assertEquals(1, verifyProjection(otherCase, temporal).size());
      assertEquals(CHANGED, compare(otherCase, temporal).verdict());
      assertEquals(1, verifyProjection(rules(), temporal).size(), "A missing type is not a proof");
      assertFalse(verifyProjection(null, temporal).isEmpty());
      // Rules of another family beside the type are refused, even with the right type.
      assertEquals(1, verifyProjection(stored.deepCopy().put("maxLength", 10), temporal).size());
      assertEquals(CHANGED, compare(stored.deepCopy().put("numberType", "xsd:int"), temporal).verdict());
    }
    var date = map(Synthetic.nonEnumerated("8600102", "1", "DATE"));
    var dateTime = map(Synthetic.nonEnumerated("8600103", "1", "DATETIME"));
    assertEquals(CHANGED, compare(rules().put("temporalType", "xsd:dateTime"), date).verdict());
    assertFalse(verifyProjection(rules().put("temporalType", "xsd:date"), dateTime).isEmpty());
  }

  @Test void otherFamiliesNeverAcceptATemporalType() {
    var text = map(Synthetic.nonEnumerated("8200001", "1", "CHARACTER").lengths("2", "35"));
    var temporalText = rules().put("minLength", 2).put("maxLength", 35).put("temporalType", "xsd:date");
    assertEquals(CHANGED, compare(temporalText, text).verdict());
    assertEquals(1, verifyProjection(temporalText, text).size());
    var number = map(Synthetic.nonEnumerated("8300001", "1", "NUMBER"));
    var temporalNumber = rules().put("numberType", "xsd:float").put("temporalType", "xsd:time");
    assertEquals(CHANGED, compare(temporalNumber, number).verdict());
    assertEquals(1, verifyProjection(temporalNumber, number).size());
    var codes = map(ApplierTest.smoking("1"));
    assertEquals(CHANGED, compare(rules().put("temporalType", "xsd:date"), codes).verdict());
  }

  @Test void anExternalCollectionCannotBeProvedEquivalentByCountsOrByExplicitMembersBesideIt() {
    var codes = map(ApplierTest.smoking("1"));
    for (String source : List.of("ontologies", "branches", "valueSets")) {
      for (var current : List.of(rules(), classes(codes, 3))) {
        var extra = current.putArray(source);
        extra.addObject().put("numTerms", 3);
        extra.addObject().put("numTerms", 1);
        extra.addObject();
        assertEquals(UNVERIFIABLE, RuleComparator.compare(current, codes).verdict(), source);
        assertFalse(verifyProjection(current, codes).isEmpty());
      }
    }
  }
}
