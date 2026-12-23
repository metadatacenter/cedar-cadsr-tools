package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.apply.Applier;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.DomainAction;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.DomainState;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.FieldAction;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.FieldPlan;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.FIELDS;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.apply;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.cedar;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.domain;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.field;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.fieldFor;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.plan;

/**
 * A definition in which one code had more than one original value meaning binds only to fields it creates, or to
 * fields already bound to it exactly. Every other existing field is retained for review, because its recorded
 * answers can hold the code under the earlier meaning.
 *
 * <p>Code 02 of the synthetic domain has a retired value meaning (end date 1 January 2020) and a different current
 * one, with distinct labels. Every identifier, label and version is invented.
 */
class CollisionRebindingTest {

  private static final JsonNodeFactory F = JsonNodeFactory.instance;
  private static final String REVIEW = "code-meaning-review-required";
  private static final String DOMAIN_ID = "8900001";
  private static final String RETIRED = "1/1/2020 0:0:0";
  private static final ImportOptions WIDENING = ImportOptions.defaults().withAllowWidening(true);

  /** Code 02 carries value meaning 6900002v1 (retired) and value meaning 6900003v2 (current). */
  static Synthetic.Domain colliding(String version) {
    return Synthetic.enumerated(DOMAIN_ID, version).name("Tobacco use status")
        .pv("01", "Never used tobacco", "6900001", "1", "C96900001", null)
        .pv("02", "Ex-smoker", "6900002", "1", "C96900002", RETIRED)
        .pv("02", "Former tobacco user", "6900003", "2", "C96900003", null)
        .pv("03", "Current tobacco user", "6900004", "1", "C96900004", null);
  }

  /** The same codes with one value meaning each. */
  static Synthetic.Domain plain(String version) {
    return Synthetic.enumerated(DOMAIN_ID, version).name("Tobacco use status")
        .pv("01", "Never used tobacco", "6900001", "1", "C96900001", null)
        .pv("02", "Former tobacco user", "6900003", "2", "C96900003", null)
        .pv("03", "Current tobacco user", "6900004", "1", "C96900004", null);
  }

  private static String export(Synthetic.Cde... cdes) {
    String[] xml = new String[cdes.length];
    for (int i = 0; i < cdes.length; i++) {
      xml[i] = cdes[i].xml();
    }
    return Synthetic.export(xml);
  }

  private static void assertRetainedForReview(ImportPlan plan, String cde, String fieldId) {
    FieldPlan field = field(plan, cde, "1");
    assertEquals(FieldAction.RETAIN, field.action, plan.toJson().toPrettyString());
    assertEquals(REVIEW, field.reasonCode);
    assertEquals(fieldId, field.existingId);
    String detail = Checks.present(field.reasonDetail, "the reason the field is retained for review");
    assertTrue(detail.contains(fieldId), detail);
    assertTrue(detail.contains(DOMAIN_ID), detail);
    assertTrue(plan.findings.stream().anyMatch(f -> f.code().equals(REVIEW)
        && f.subject().equals("cde:" + cde + "v1") && f.severity() == Finding.Severity.ERROR));
  }

  /** The effective rules a field bound to the domain stores, taken from a separate catalog. */
  private static ObjectNode boundRules(Synthetic.Domain domain) throws Exception {
    FakeCedar other = cedar();
    Ledger ledger = Ledger.inMemory();
    assertEquals(0, apply(other, ledger, plan(other, ledger, export(Synthetic.cde("7999999", "1").domain(domain))))
        .failures());
    return fieldFor(other, "7999999", "1.0.0").get("_valueConstraints").deepCopy();
  }

  @Test
  void separateAnswersSurvivePublicationAndReplayWithoutReinterpretingAnExistingField() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    ObjectNode rules = F.objectNode();
    rules.putArray("classes").addObject().put("uri", "urn:old:01").put("prefLabel", "01");
    String id = cedar.seedLegacyField(FIELDS, "7900088", "1.0.0", "bibo:published", rules, "@id");
    ObjectNode before = cedar.field(id).deepCopy();
    var input = Synthetic.enumerated(DOMAIN_ID, "1").pv("01", "Unable", "311").pv("01", "Difficult", "312");
    String xml = export(Synthetic.cde("7900088", "1").domain(input), Synthetic.cde("7900089", "1").domain(input));
    var opt = WIDENING.withSeparateCodeMeanings(true);
    var first = plan(cedar, ledger, xml, opt);
    assertRetainedForReview(first, "7900088", id);
    assertEquals(FieldAction.CREATE_BOUND, field(first, "7900089", "1").action);
    assertEquals(0, apply(cedar, ledger, first).failures());
    var answers = fieldFor(cedar, "7900089", "1.0.0").at("/_valueConstraints/classes");
    assertEquals(2, answers.size());
    assertTrue(answers.at("/0/uri").asText().endsWith("/meanings/311/versions/1/codes/01"));
    assertTrue(answers.at("/1/uri").asText().endsWith("/meanings/312/versions/1/codes/01"));
    var replay = plan(cedar, ledger, xml, opt);
    assertRetainedForReview(replay, "7900088", id);
    assertEquals(FieldAction.ALREADY_BOUND, field(replay, "7900089", "1").action);
    assertEquals(0, replay.pendingWrites());
    assertEquals(before, cedar.field(id));
  }

  @Test
  void aNewFieldIsCreatedAndAnExactReplayWritesNothing() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    String xml = export(Synthetic.cde("7900001", "1").domain(colliding("1")));

    ImportPlan first = plan(cedar, ledger, xml);
    ImportPlan.DomainPlan domain = domain(first, new DomainKey(DOMAIN_ID, "1"));
    assertEquals(DomainState.MAPPED, domain.state, first.toJson().toPrettyString());
    assertTrue(domain.mapping.hasCodeCollisions());
    assertEquals(DomainAction.CREATE, domain.action);
    assertEquals(FieldAction.CREATE_BOUND, field(first, "7900001", "1").action);
    assertEquals(0, apply(cedar, ledger, first).failures());

    long writes = cedar.writes();
    ImportPlan replay = plan(cedar, ledger, xml, WIDENING);
    assertEquals(DomainAction.REUSE, domain(replay, new DomainKey(DOMAIN_ID, "1")).action);
    assertEquals(FieldAction.ALREADY_BOUND, field(replay, "7900001", "1").action);
    assertEquals(0, replay.pendingWrites(), replay.toJson().toPrettyString());
    assertFalse(replay.findings.stream().anyMatch(f -> f.code().equals(REVIEW)));
    assertEquals(0, apply(cedar, ledger, replay).writes());
    assertEquals(writes, cedar.writes());
  }

  @Test
  void anInterruptedCreationPublishesItsOwnBoundDraft() throws Exception {
    FakeCedar cedar = cedar().failNext("publishField");
    Ledger ledger = Ledger.inMemory();
    String xml = export(Synthetic.cde("7900002", "1").domain(colliding("1")));
    assertEquals(1, apply(cedar, ledger, plan(cedar, ledger, xml)).failures());
    String draftId = ledger.field("7900002", "1").orElseThrow().fieldId();
    assertEquals("bibo:draft", cedar.field(draftId).path("bibo:status").asText());

    ImportPlan retry = plan(cedar, ledger, xml);
    assertEquals(FieldAction.PUBLISH_BOUND_DRAFT, field(retry, "7900002", "1").action, retry.toJson().toPrettyString());
    assertEquals(0, apply(cedar, ledger, retry).failures());
    assertEquals(1, cedar.fieldCount());
    assertEquals("bibo:published", cedar.field(draftId).path("bibo:status").asText());
    assertEquals(0, plan(cedar, ledger, xml).pendingWrites());
  }

  @Test
  void aBoundDraftWithoutProofOfCreationIsRetained() throws Exception {
    // A draft bound in place, as the ledger records it, and a draft bound exactly that the ledger does not know.
    FakeCedar cedar = cedar().failNext("publishField");
    Ledger ledger = Ledger.inMemory();
    Synthetic.Cde own = Synthetic.cde("7900003", "1").domain(colliding("1"));
    assertEquals(1, apply(cedar, ledger, plan(cedar, ledger, export(own))).failures());
    Ledger.FieldEntry created = ledger.field("7900003", "1").orElseThrow();
    ledger.putField(new Ledger.FieldEntry(created.cdePublicId(), created.cdeVersion(), created.fieldId(),
        created.fieldVersion(), "bound", created.constraintId(), created.constraintVersion(), null, null, null),
        "field-bound");
    ObjectNode inPlace = cedar.field(created.fieldId()).deepCopy();

    ObjectNode rules = inPlace.get("_valueConstraints").deepCopy();
    String unknownId = cedar.seedLegacyField(FIELDS, "7900004", "1.0.0", "bibo:draft", rules, "@id");
    cedar.field(unknownId).set("_valueConstraintRef", inPlace.get("_valueConstraintRef").deepCopy());
    cedar.field(unknownId).set("_ui", inPlace.get("_ui").deepCopy());
    ObjectNode unknown = cedar.field(unknownId).deepCopy();

    String xml = export(own, Synthetic.cde("7900004", "1").domain(colliding("1")));
    ImportPlan plan = plan(cedar, ledger, xml, WIDENING);
    assertEquals(DomainAction.REUSE, domain(plan, new DomainKey(DOMAIN_ID, "1")).action);
    assertRetainedForReview(plan, "7900003", created.fieldId());
    assertRetainedForReview(plan, "7900004", unknownId);
    assertEquals(0, plan.pendingWrites(), plan.toJson().toPrettyString());

    int fields = cedar.fieldCount();
    apply(cedar, ledger, plan);
    assertEquals(fields, cedar.fieldCount());
    assertEquals(inPlace, cedar.field(created.fieldId()));
    assertEquals(unknown, cedar.field(unknownId));
  }

  @Test
  void legacyFieldsAreRetainedEvenWhenUnverifiableAndWideningIsAllowed() throws Exception {
    FakeCedar cedar = cedar();
    ObjectNode legacyRules = F.objectNode().put("requiredValue", false).put("multipleChoice", false);
    legacyRules.putArray("valueSets").addObject().put("vsCollection", "CADSR-VS").put("numTerms", 3)
        .put("uri", "https://cadsr.nci.nih.gov/metadata/CADSR-VS/VD8900001v1");
    String published = cedar.seedLegacyField(FIELDS, "7900011", "1.0.0", "bibo:published", legacyRules, "@id");
    String draft = cedar.seedLegacyField(FIELDS, "7900012", "1.0.0", "bibo:draft", legacyRules.deepCopy(), "@id");
    ObjectNode publishedBefore = cedar.field(published).deepCopy();
    ObjectNode draftBefore = cedar.field(draft).deepCopy();
    Ledger ledger = Ledger.inMemory();
    String xml = export(Synthetic.cde("7900011", "1").domain(colliding("1")),
        Synthetic.cde("7900012", "1").domain(colliding("1")));

    for (ImportOptions options : new ImportOptions[] {ImportOptions.defaults(), WIDENING}) {
      ImportPlan plan = plan(cedar, ledger, xml, options);
      assertRetainedForReview(plan, "7900011", published);
      assertRetainedForReview(plan, "7900012", draft);
    }
    ImportPlan plan = plan(cedar, ledger, xml, WIDENING);
    assertEquals(1, plan.pendingWrites(), "Only the definition is published");
    assertEquals(0, apply(cedar, ledger, plan).failures());
    assertEquals(2, cedar.fieldCount(), "No successor is created");
    assertEquals(publishedBefore, cedar.field(published));
    assertEquals(draftBefore, cedar.field(draft));
  }

  @Test
  void aLegacyFieldWithIdenticalCodesAndAnswerIrisIsRetained() throws Exception {
    // Control: with one value meaning per code, the same legacy field gains a bound successor.
    FakeCedar plainCedar = cedar();
    plainCedar.seedLegacyField(FIELDS, "7900021", "1.0.0", "bibo:published", boundRules(plain("1")), "@id");
    Ledger plainLedger = Ledger.inMemory();
    ImportPlan control = plan(plainCedar, plainLedger, export(Synthetic.cde("7900021", "1").domain(plain("1"))));
    assertEquals(FieldAction.SUCCESSOR_AND_BIND, field(control, "7900021", "1").action,
        control.toJson().toPrettyString());

    FakeCedar cedar = cedar();
    String legacyId = cedar.seedLegacyField(FIELDS, "7900021", "1.0.0", "bibo:published",
        boundRules(colliding("1")), "@id");
    ObjectNode before = cedar.field(legacyId).deepCopy();
    Ledger ledger = Ledger.inMemory();
    String xml = export(Synthetic.cde("7900021", "1").domain(colliding("1")));
    ImportPlan plan = plan(cedar, ledger, xml, WIDENING);
    assertRetainedForReview(plan, "7900021", legacyId);
    assertEquals(0, apply(cedar, ledger, plan).failures());
    assertEquals(1, cedar.fieldCount());
    assertEquals(before, cedar.field(legacyId));
  }

  @Test
  void aFieldBoundToAnEarlierRevisionIsNotRebound() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    assertEquals(0, apply(cedar, ledger,
        plan(cedar, ledger, export(Synthetic.cde("7900031", "1").domain(plain("1"))))).failures());
    ObjectNode boundBefore = fieldFor(cedar, "7900031", "1.0.0").deepCopy();
    String boundId = boundBefore.path("@id").asText();

    String changed = export(Synthetic.cde("7900031", "1").domain(colliding("2")));
    ImportPlan plan = plan(cedar, ledger, changed, WIDENING);
    assertEquals(DomainAction.REVISE, domain(plan, new DomainKey(DOMAIN_ID, "2")).action);
    assertRetainedForReview(plan, "7900031", boundId);
    assertEquals(0, apply(cedar, ledger, plan).failures());
    assertEquals(1, cedar.fieldCount());
    assertEquals(boundBefore, cedar.field(boundId));
  }

  @Test
  void anExactBindingWithChangedEffectiveRulesIsRetained() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    String xml = export(Synthetic.cde("7900041", "1").domain(colliding("1")));
    assertEquals(0, apply(cedar, ledger, plan(cedar, ledger, xml)).failures());
    ObjectNode stored = fieldFor(cedar, "7900041", "1.0.0");
    String fieldId = stored.path("@id").asText();
    ((ObjectNode) stored.at("/_valueConstraints/classes/0")).put("label", "Ex-smoker");
    ObjectNode before = stored.deepCopy();

    ImportPlan plan = plan(cedar, ledger, xml, WIDENING);
    assertEquals(DomainAction.REUSE, domain(plan, new DomainKey(DOMAIN_ID, "1")).action);
    assertRetainedForReview(plan, "7900041", fieldId);
    assertTrue(Checks.present(field(plan, "7900041", "1").reasonDetail, "the reason the field is retained")
        .contains("effective rules"));
    assertTrue(plan.findings.stream().anyMatch(f -> f.code().equals("bound-rules-differ")),
        "Reconciliation still sees the drift");
    long writes = cedar.writes();
    apply(cedar, ledger, plan);
    assertEquals(writes, cedar.writes());
    assertEquals(before, cedar.field(fieldId));
  }

  @Test
  void theRefusalDoesNotReachDomainsWithoutCollisions() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    ImportPlan plan = plan(cedar, ledger, export(Synthetic.cde("7900051", "1").domain(plain("1"))));
    assertFalse(domain(plan, new DomainKey(DOMAIN_ID, "1")).mapping.hasCodeCollisions());
    assertEquals(FieldAction.CREATE_BOUND, field(plan, "7900051", "1").action);
    Applier.Result result = apply(cedar, ledger, plan);
    assertEquals(0, result.failures(), result.report().toPrettyString());
  }

  @Test void sameVersionCannotChangeHistoryBehindAnIdenticalDisplay(@org.junit.jupiter.api.io.TempDir java.nio.file.Path work)
      throws Exception {
    FakeCedar cedar = cedar();
    var file = work.resolve("ledger.json");
    Ledger ledger = Ledger.open(file);
    String xml = export(Synthetic.cde("7900061", "1").domain(colliding("1")));
    assertEquals(0, apply(cedar, ledger, plan(cedar, ledger, xml)).failures());
    var key = new DomainKey(DOMAIN_ID, "1");
    var saved = Ledger.open(file);
    var previous = saved.domain(key).orElseThrow();
    assertTrue(saved.hasCodeHistory(previous.constraintId()));
    assertEquals(DomainAction.REUSE, domain(plan(cedar, saved, xml), key).action);

    for (String changed : java.util.List.of(xml.replace("6900002", "6900999"),
        export(Synthetic.cde("7900061", "1").domain(plain("1"))))) {
      var refused = plan(cedar, saved, changed, WIDENING);
      assertEquals("same-version-code-history-changed", domain(refused, key).reasonCode);
      assertEquals(previous.ruleDigest(), domain(refused, key).mapping.ruleDigest());
      assertEquals(FieldAction.RETAIN, field(refused, "7900061", "1").action);
      assertEquals(0, refused.pendingWrites());
      assertFalse(refused.crosswalk().path("domains").has(key.asString()));
    }
    var next = plan(cedar, saved, export(Synthetic.cde("7900061", "1").domain(plain("2"))), WIDENING);
    assertEquals(REVIEW, field(next, "7900061", "1").reasonCode);
    assertEquals(FieldAction.RETAIN, field(next, "7900061", "1").action);
  }

  @Test void newHistoryCannotBeAdoptedIntoAnExistingLedgerWithOnlyAProjectedDigest() throws Exception {
    FakeCedar cedar = cedar();
    var ledger = Ledger.inMemory();
    String original = export(Synthetic.cde("7900062", "1").domain(plain("1")));
    assertEquals(0, apply(cedar, ledger, plan(cedar, ledger, original)).failures());
    var next = plan(cedar, ledger, export(Synthetic.cde("7900062", "1").domain(colliding("1"))));
    assertEquals("same-version-code-history-changed", domain(next, new DomainKey(DOMAIN_ID, "1")).reasonCode);
    assertEquals(0, next.pendingWrites());
  }

  @Test void aFreshLedgerKeepsTheRecoveredHistoryWithoutRewritingAnyArtifact() throws Exception {
    FakeCedar cedar = cedar();
    var ledger = Ledger.inMemory();
    String xml = export(Synthetic.cde("7900071", "1").domain(colliding("1")));
    assertEquals(0, apply(cedar, ledger, plan(cedar, ledger, xml)).failures());
    var recovered = Ledger.inMemory();
    assertEquals(0, apply(cedar, recovered, plan(cedar, recovered, xml)).writes());
    var next = plan(cedar, recovered, xml.replace("6900002", "6900999"));
    assertEquals("same-version-code-history-changed", domain(next, new DomainKey(DOMAIN_ID, "1")).reasonCode);
    assertEquals(0, next.pendingWrites());
  }

  @Test void duplicateStoredIriCannotHideAConflictingLabelOnReplay() throws Exception {
    var mapping = DomainMapperTest.map(colliding("1"));
    var projection = boundRules(colliding("1"));
    var rows = projection.withArray("classes");
    var earlier = (ObjectNode) rows.get(1).deepCopy();
    earlier.put("label", "Other meaning");
    rows.insert(0, earlier);
    var drift = org.metadatacenter.cadsr.ingestor.direct.mapping.RuleComparator.verifyProjection(projection, mapping);
    assertFalse(drift.isEmpty());
  }
}
