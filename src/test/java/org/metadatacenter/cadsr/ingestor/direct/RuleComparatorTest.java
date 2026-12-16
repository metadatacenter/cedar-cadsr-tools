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
    var current = rules().put("numberType", number.rules().path("datatype").asText())
        .put("minValue", "0.00").put("maxValue", 100).put("unitOfMeasure", "mg").put("decimalPlace", 2);
    assertEquals(SAME, compare(current, number).verdict());
    assertTrue(verifyProjection(current, number).isEmpty());
    assertEquals(CHANGED, compare(current.deepCopy().put("minLength", 4), number).verdict());
    assertEquals(NARROWED, compare(current.deepCopy().put("decimalPlace", 3), number).verdict());
    assertEquals(WIDENED, compare(current.deepCopy().put("decimalPlace", 1), number).verdict());
    assertEquals(CHANGED, compare(current.deepCopy().put("unitOfMeasure", "g"), number).verdict());
    assertEquals(CHANGED, compare(current.deepCopy().put("numberType", "xsd:byte"), number).verdict());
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
