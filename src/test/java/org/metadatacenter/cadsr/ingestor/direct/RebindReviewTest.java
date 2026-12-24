package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.FieldAction;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.FIELDS;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.apply;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.cedar;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.field;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.fieldFor;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.plan;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.smoking;

/** An existing field whose rules or meanings are not proved equivalent stays as it is, whatever the options. */
class RebindReviewTest {

  private static final JsonNodeFactory F = JsonNodeFactory.instance;
  private static final String PUBLISHED = "7910001";
  private static final String DRAFT = "7910002";

  /** Inline rules that match the smoking domain exactly. */
  private static ObjectNode provedRules() {
    ObjectNode rules = F.objectNode().put("requiredValue", true).put("multipleChoice", false);
    var classes = rules.putArray("classes");
    DomainMapperTest.map(smoking("1")).entries().forEach(entry ->
        classes.addObject().put("uri", entry.iri()).put("label", entry.label()));
    return rules;
  }

  private static String export(Synthetic.Domain domain) {
    return Synthetic.export(Synthetic.cde(PUBLISHED, "1").domain(domain).xml(),
        Synthetic.cde(DRAFT, "1").domain(domain).xml());
  }

  private static void assertRetained(Consumer<ObjectNode> edit) throws Exception {
    ObjectNode rules = provedRules();
    edit.accept(rules);
    FakeCedar cedar = cedar();
    String published = cedar.seedLegacyField(FIELDS, PUBLISHED, "1.0.0", "bibo:published", rules.deepCopy(), "@id");
    String draft = cedar.seedLegacyField(FIELDS, DRAFT, "1.0.0", "bibo:draft", rules.deepCopy(), "@id");
    ObjectNode publishedBefore = cedar.field(published).deepCopy();
    ObjectNode draftBefore = cedar.field(draft).deepCopy();
    Ledger ledger = Ledger.inMemory();
    for (boolean widening : List.of(false, true)) {
      ImportPlan plan = plan(cedar, ledger, export(smoking("1")), ImportOptions.defaults().withAllowWidening(widening));
      for (String cde : List.of(PUBLISHED, DRAFT)) {
        assertEquals(FieldAction.RETAIN, field(plan, cde, "1").action, plan.toJson().toPrettyString());
        assertEquals("rebind-review-required", field(plan, cde, "1").reasonCode);
        assertTrue(plan.findings.stream().anyMatch(f -> f.code().equals("rebind-review-required")
            && f.subject().equals("cde:" + cde + "v1") && f.severity() == Finding.Severity.ERROR));
      }
      assertEquals(0, apply(cedar, ledger, plan).failures());
      assertEquals(2, cedar.fieldCount(), "No successor is created");
      assertEquals(publishedBefore, cedar.field(published));
      assertEquals(draftBefore, cedar.field(draft));
    }
  }

  @Test void aProvedBindingKeepsItsDefaultAndNeedsNoReview() throws Exception {
    ObjectNode rules = provedRules();
    ObjectNode preset = F.objectNode().put("termUri", rules.at("/classes/1/uri").asText())
        .put("rdfs:label", "Former smoker");
    rules.set("defaultValue", preset);
    rules.putArray("actions");
    FakeCedar cedar = cedar();
    cedar.seedLegacyField(FIELDS, PUBLISHED, "1.0.0", "bibo:published", rules.deepCopy(), "@id");
    cedar.seedLegacyField(FIELDS, DRAFT, "1.0.0", "bibo:draft", rules.deepCopy(), "@id");
    Ledger ledger = Ledger.inMemory();
    ImportPlan plan = plan(cedar, ledger, export(smoking("1")));
    assertEquals(FieldAction.SUCCESSOR_AND_BIND, field(plan, PUBLISHED, "1").action, plan.toJson().toPrettyString());
    assertEquals(FieldAction.UPDATE_DRAFT, field(plan, DRAFT, "1").action);
    assertEquals(0, apply(cedar, ledger, plan).failures());
    for (ObjectNode bound : List.of(fieldFor(cedar, PUBLISHED, "1.0.1"), fieldFor(cedar, DRAFT, "1.0.0"))) {
      assertEquals(preset, bound.at("/_valueConstraints/defaultValue"));
      assertTrue(bound.at("/_valueConstraints/requiredValue").asBoolean());
    }
    assertEquals(0, plan(cedar, ledger, export(smoking("1"))).pendingWrites());
  }

  @Test void unprovedRulesMeaningsAndDefaultsAreRetained() throws Exception {
    assertRetained(rules -> ((ObjectNode) rules.at("/classes/1")).put("label", "Ex-smoker"));
    assertRetained(rules -> {
      for (var row : rules.path("classes")) {
        String iri = row.path("uri").asText();
        ((ObjectNode) row).put("uri", "urn:old:" + iri).put("prefLabel", iri.substring(iri.length() - 2));
      }
    });
    assertRetained(rules -> rules.putArray("actions").addObject().put("action", "delete")
        .put("termUri", rules.at("/classes/2/uri").asText()));
    assertRetained(rules -> rules.putArray("exclusions").add(rules.at("/classes/2/uri").asText()));
    assertRetained(rules -> rules.putObject("defaultValue").put("termUri", "urn:old:02")
        .put("rdfs:label", "Former smoker"));
    assertRetained(rules -> {
      rules.remove("classes");
      rules.putArray("branches").addObject().put("acronym", "SYNTH").put("uri", "urn:branch");
    });
  }

  @Test void aRelabeledDomainVersionDoesNotRebindTheFieldOfTheEarlierOne() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    assertEquals(0, apply(cedar, ledger, plan(cedar, ledger, export(smoking("1")))).failures());
    ObjectNode before = fieldFor(cedar, PUBLISHED, "1.0.0").deepCopy();
    var relabeled = Synthetic.enumerated("8500001", "2").name("Smoking status").pv("01", "Never smoker", "6510001")
        .pv("02", "Quit within a year", "6510009").pv("03", "Current smoker", "6510003");
    ImportPlan plan = plan(cedar, ledger, export(relabeled));
    assertEquals("SAME", field(plan, PUBLISHED, "1").comparison, "The identifiers alone do not reveal the change");
    assertEquals("rebind-review-required", field(plan, PUBLISHED, "1").reasonCode);
    assertEquals(0, apply(cedar, ledger, plan).failures());
    assertEquals(2, cedar.fieldCount());
    assertEquals(before, fieldFor(cedar, PUBLISHED, "1.0.0"));
  }

  @Test void aDraftEditedAfterPlanningIsNotOverwritten() throws Exception {
    FakeCedar cedar = cedar();
    String id = cedar.seedLegacyField(FIELDS, DRAFT, "1.0.0", "bibo:draft", provedRules(), "@id");
    Ledger ledger = Ledger.inMemory();
    String xml = Synthetic.export(Synthetic.cde(DRAFT, "1").domain(smoking("1")).xml());
    ImportPlan plan = plan(cedar, ledger, xml);
    assertEquals(FieldAction.UPDATE_DRAFT, field(plan, DRAFT, "1").action);
    ((ObjectNode) cedar.field(id).get("_valueConstraints")).putArray("actions").addObject().put("action", "delete");
    assertApplyLeavesDraft(cedar, ledger, plan, id);
  }

  @Test void aDraftWhoseVerdictChangedAfterPlanningIsNotOverwritten() throws Exception {
    FakeCedar cedar = cedar();
    String id = cedar.seedLegacyField(FIELDS, DRAFT, "1.0.0", "bibo:draft", F.objectNode().put("maxLength", 16),
        "@value");
    Ledger ledger = Ledger.inMemory();
    String xml = Synthetic.export(Synthetic.cde(DRAFT, "1")
        .domain(Synthetic.nonEnumerated("8500111", "1", "CHARACTER").lengths(null, "16")).xml());
    ImportPlan plan = plan(cedar, ledger, xml);
    assertEquals("SAME", field(plan, DRAFT, "1").comparison);
    ((ObjectNode) cedar.field(id).get("_valueConstraints")).put("maxLength", 10);
    assertApplyLeavesDraft(cedar, ledger, plan, id);
  }

  private static void assertApplyLeavesDraft(FakeCedar cedar, Ledger ledger, ImportPlan plan, String id) {
    ObjectNode before = cedar.field(id).deepCopy();
    var result = apply(cedar, ledger, plan);
    assertEquals(1, result.failures(), result.report().toPrettyString());
    assertEquals(before, cedar.field(id));
    assertFalse(cedar.field(id).has("_valueConstraintRef"));
    assertTrue(result.findings().stream().anyMatch(f -> f.code().equals("field-write-failed")));
  }
}
