package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.apply.Applier;
import org.metadatacenter.cadsr.ingestor.direct.apply.Reconciler;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.DomainAction;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.FieldAction;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.FieldPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;
import org.metadatacenter.cadsr.ingestor.direct.plan.Planner;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end runs of the direct importer against an in-memory CEDAR. Each test follows the operator procedure:
 * plan, apply, then plan again to confirm the catalog is reconciled.
 */
class ApplierTest {

  static final String CONSTRAINTS = FakeCedar.BASE + "folders/constraints";
  static final String FIELDS = FakeCedar.BASE + "folders/fields";
  static final String CATEGORY = FakeCedar.BASE + "categories/synthetic-item";
  private static final JsonNodeFactory F = JsonNodeFactory.instance;

  static FakeCedar cedar() {
    ObjectNode tree = F.objectNode().put("@id", FakeCedar.BASE + "categories/root").put("schema:identifier", "root");
    ObjectNode cadsr = tree.putArray("children").addObject().put("@id", FakeCedar.BASE + "categories/cadsr")
        .put("schema:identifier", "CADSR-CATEGORY-ID");
    cadsr.putArray("children").addObject().put("@id", CATEGORY)
        .put("schema:identifier", "CADSR-CATEGORY-ID/SYNTH_V1/9000001_V1/9000002_V1");
    return new FakeCedar().categoryTree(tree);
  }

  static ImportPlan plan(FakeCedar cedar, Ledger ledger, String xml) throws Exception {
    return plan(cedar, ledger, xml, ImportOptions.defaults());
  }

  static ImportPlan plan(FakeCedar cedar, Ledger ledger, String xml, ImportOptions options) throws Exception {
    CadsrXmlReader.ReadResult read = CadsrXmlReader.readXml("export.xml", xml);
    Inventory inventory = Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger);
    return new Planner(options).plan(read, inventory, ledger);
  }

  static Applier.Result apply(FakeCedar cedar, Ledger ledger, ImportPlan plan) {
    return new Applier(cedar, ledger, CONSTRAINTS, FIELDS, null, 25).apply(plan);
  }

  static FieldPlan field(ImportPlan plan, String publicId, String version) {
    return plan.fields.stream().filter(f -> f.cdePublicId.equals(publicId) && f.cdeVersion.equals(version))
        .findFirst().orElseThrow();
  }

  static ImportPlan.DomainPlan domain(ImportPlan plan, DomainKey key) {
    return Checks.present(plan.domain(key), "the plan for value domain " + key.asString());
  }

  static ObjectNode fieldFor(FakeCedar cedar, String identifier, String version) {
    return cedar.fields().values().stream()
        .filter(f -> identifier.equals(f.path("schema:identifier").asText())
            && version.equals(f.path("pav:version").asText()))
        .findFirst().orElseThrow();
  }

  static Synthetic.Domain smoking(String version) {
    return Synthetic.enumerated("8500001", version).name("Smoking status")
        .pv("01", "Never smoker", "6510001").pv("02", "Former smoker", "6510002").pv("03", "Current smoker", "6510003");
  }

  static String sharedExport() {
    return Synthetic.export(
        Synthetic.cde("7500001", "1").name("Smoking status at enrollment")
            .question("What was your smoking status at enrollment?").domain(smoking("1")).xml(),
        Synthetic.cde("7500002", "1").name("Smoking status at follow-up")
            .question("What is your smoking status now?").alternate("Current smoking status")
            .domain(smoking("1")).xml(),
        Synthetic.cde("7500003", "2").name("Specimen identifier")
            .domain(Synthetic.nonEnumerated("8500002", "1", "CHARACTER").lengths("6", "16")).xml());
  }

  @Test
  void twoCdesShareOneDefinitionAndAnIdenticalSecondRunWritesNothing() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    ImportPlan first = plan(cedar, ledger, sharedExport());
    assertEquals(DomainAction.CREATE, domain(first, new DomainKey("8500001", "1")).action);
    assertEquals(List.of("7500001v1", "7500002v1"), domain(first, new DomainKey("8500001", "1")).usedBy);
    assertEquals(1, first.statistics.path("sharedDomains").asInt());

    Applier.Result result = apply(cedar, ledger, first);
    assertEquals(0, result.failures(), result.report().toPrettyString());
    assertEquals(2, cedar.constraintCount());
    assertEquals(3, cedar.fieldCount());

    ObjectNode enrollment = fieldFor(cedar, "7500001", "1.0.0");
    ObjectNode followUp = fieldFor(cedar, "7500002", "1.0.0");
    assertEquals(enrollment.get("_valueConstraintRef"), followUp.get("_valueConstraintRef"));
    assertEquals("1.0.0", enrollment.at("/_valueConstraintRef/version").asText());
    assertEquals("Smoking status at enrollment (7500001)", enrollment.path("schema:name").asText());
    assertEquals("Smoking status at follow-up (7500002)", followUp.path("schema:name").asText());
    assertEquals("What was your smoking status at enrollment?", enrollment.path("skos:prefLabel").asText());
    assertEquals("Current smoking status", followUp.path("skos:altLabel").get(0).asText());
    assertEquals("bibo:published", enrollment.path("bibo:status").asText());
    assertEquals(3, enrollment.at("/_valueConstraints/classes").size());
    assertEquals("Never smoker", enrollment.at("/_valueConstraints/classes/0/label").asText());
    assertTrue(enrollment.at("/_valueConstraints/classes/0/uri").asText().endsWith("/8500001/codes/01"));
    assertEquals(List.of(CATEGORY), cedar.categoriesOf(enrollment.path("@id").asText()));
    ObjectNode specimen = fieldFor(cedar, "7500003", "2.0.0");
    assertEquals(16, specimen.at("/_valueConstraints/maxLength").asInt());

    long writesBefore = cedar.writes();
    ImportPlan second = plan(cedar, ledger, sharedExport());
    assertEquals(0, second.pendingWrites(), second.toJson().toPrettyString());
    second.fields.forEach(f -> assertEquals(FieldAction.ALREADY_BOUND, f.action));
    Applier.Result again = apply(cedar, ledger, second);
    assertEquals(0, again.writes());
    assertEquals(writesBefore, cedar.writes());
    assertEquals(2, cedar.constraintCount());
    assertEquals(3, cedar.fieldCount());
    assertTrue(Reconciler.reconcile(second, Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger), ledger)
        .path("reconciled").asBoolean());
  }

  @Test
  void distinctDomainsWithIdenticalLabelsStaySeparate() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    String xml = Synthetic.export(
        Synthetic.cde("7500011", "1").domain(Synthetic.enumerated("8500011", "1").pv("Y", "Yes", "1").pv("N", "No", "2")).xml(),
        Synthetic.cde("7500012", "1").domain(Synthetic.enumerated("8500012", "1").pv("Y", "Yes", "1").pv("N", "No", "2")).xml());
    ImportPlan plan = plan(cedar, ledger, xml);
    apply(cedar, ledger, plan);
    assertEquals(2, cedar.constraintCount());
    JsonNode a = fieldFor(cedar, "7500011", "1.0.0");
    JsonNode b = fieldFor(cedar, "7500012", "1.0.0");
    assertNotEquals(a.at("/_valueConstraintRef/id"), b.at("/_valueConstraintRef/id"));
    assertNotEquals(a.at("/_valueConstraints/classes/0/uri"), b.at("/_valueConstraints/classes/0/uri"));
  }

  @Test
  void retryInterruptedBetweenPublishingAndBindingReusesThePublishedRevision() throws Exception {
    FakeCedar cedar = cedar().failNext("createField");
    Ledger ledger = Ledger.inMemory();
    String xml = Synthetic.export(Synthetic.cde("7500021", "1").domain(smoking("1")).xml());
    Applier.Result interrupted = apply(cedar, ledger, plan(cedar, ledger, xml));
    assertEquals(1, interrupted.failures());
    assertEquals(1, cedar.constraintCount());
    assertEquals(0, cedar.fieldCount());

    ImportPlan retry = plan(cedar, ledger, xml);
    assertEquals(DomainAction.REUSE, domain(retry, new DomainKey("8500001", "1")).action);
    assertEquals(FieldAction.CREATE_BOUND, field(retry, "7500021", "1").action);
    assertEquals(0, apply(cedar, ledger, retry).failures());
    assertEquals(1, cedar.constraintCount(), "The retry must not publish a second definition");
    assertEquals(1, cedar.fieldCount());
    assertEquals(0, plan(cedar, ledger, xml).pendingWrites());
  }

  @Test
  void lostLedgerAfterPublicationAdoptsTheProvenRevision() throws Exception {
    FakeCedar cedar = cedar();
    String xml = Synthetic.export(Synthetic.cde("7500031", "1").domain(smoking("1")).xml());
    Ledger original = Ledger.inMemory();
    apply(cedar, original, plan(cedar, original, xml));

    Ledger lost = Ledger.inMemory();
    ImportPlan recovered = plan(cedar, lost, xml);
    ImportPlan.DomainPlan domain = domain(recovered, new DomainKey("8500001", "1"));
    assertEquals(DomainAction.REUSE, domain.action);
    assertTrue(domain.recovered);
    assertEquals(FieldAction.ALREADY_BOUND, field(recovered, "7500031", "1").action);
    assertEquals(0, recovered.pendingWrites());
  }

  @Test
  void interruptedPublicationResumesTheSameDraftEvenWithoutTheLedger() throws Exception {
    FakeCedar cedar = cedar().failNext("publishConstraint");
    String xml = Synthetic.export(Synthetic.cde("7500041", "1").domain(smoking("1")).xml());
    Ledger ledger = Ledger.inMemory();
    Applier.Result interrupted = apply(cedar, ledger, plan(cedar, ledger, xml));
    assertEquals(1, interrupted.failures());
    assertEquals(1, cedar.constraintCount());
    assertEquals(0, cedar.fieldCount(), "No field may bind to a draft");

    Ledger lost = Ledger.inMemory();
    ImportPlan resume = plan(cedar, lost, xml);
    ImportPlan.DomainPlan domain = domain(resume, new DomainKey("8500001", "1"));
    assertEquals(DomainAction.PUBLISH_DRAFT, domain.action);
    assertTrue(domain.recovered);
    assertEquals(0, apply(cedar, lost, resume).failures());
    assertEquals(1, cedar.constraintCount());
    String draftId = Checks.present(domain.draftId, "the draft of the interrupted publication");
    assertEquals("bibo:published", cedar.constraint(draftId).path("bibo:status").asText());
  }

  @Test
  void publishedLegacyFieldGainsABoundSuccessorAndStaysIntact() throws Exception {
    FakeCedar cedar = cedar();
    ObjectNode legacyRules = F.objectNode().put("requiredValue", false).put("multipleChoice", false);
    legacyRules.putArray("valueSets").addObject().put("vsCollection", "CADSR-VS").put("numTerms", 3)
        .put("uri", "https://cadsr.nci.nih.gov/metadata/CADSR-VS/VD8500001v1");
    String legacyId = cedar.seedLegacyField(FIELDS, "7500051", "1.0.0", "bibo:published", legacyRules, "@id");
    ObjectNode before = cedar.field(legacyId).deepCopy();
    String xml = Synthetic.export(Synthetic.cde("7500051", "1").domain(smoking("1")).xml());
    Ledger ledger = Ledger.inMemory();

    ImportPlan plan = plan(cedar, ledger, xml);
    FieldPlan fieldPlan = field(plan, "7500051", "1");
    assertEquals(FieldAction.SUCCESSOR_AND_BIND, fieldPlan.action);
    assertEquals("1.0.1", fieldPlan.publishVersion);
    assertEquals("UNVERIFIABLE", fieldPlan.comparison);
    assertEquals(0, apply(cedar, ledger, plan).failures());

    assertEquals(before, cedar.field(legacyId), "The published legacy revision is untouched");
    ObjectNode successor = fieldFor(cedar, "7500051", "1.0.1");
    assertEquals(legacyId, successor.path("pav:previousVersion").asText());
    assertEquals("bibo:published", successor.path("bibo:status").asText());
    assertFalse(successor.path("_valueConstraints").has("valueSets"));
    assertFalse(successor.path("_valueConstraints").path("requiredValue").asBoolean(true));
    assertNotNull(successor.path("_valueConstraintRef").path("id").asText(null));
    assertEquals("Legacy question", successor.path("skos:prefLabel").asText(), "Field metadata is preserved");
    assertEquals(0, plan(cedar, ledger, xml).pendingWrites());
  }

  @Test
  void wideningAnExistingFieldIsRefusedUnlessAllowed() throws Exception {
    FakeCedar cedar = cedar();
    ObjectNode legacyRules = F.objectNode().put("requiredValue", false).put("maxLength", 10);
    String legacyId = cedar.seedLegacyField(FIELDS, "7500061", "1.0.0", "bibo:published", legacyRules, "@value");
    String xml = Synthetic.export(Synthetic.cde("7500061", "1")
        .domain(Synthetic.nonEnumerated("8500061", "1", "CHARACTER").lengths(null, "35")).xml());
    Ledger ledger = Ledger.inMemory();

    ImportPlan refused = plan(cedar, ledger, xml);
    FieldPlan fieldPlan = field(refused, "7500061", "1");
    assertEquals(FieldAction.RETAIN, fieldPlan.action);
    assertEquals("would-widen-existing-field", fieldPlan.reasonCode);
    int fieldsBefore = cedar.fieldCount();
    apply(cedar, ledger, refused);
    assertEquals(fieldsBefore, cedar.fieldCount());
    assertFalse(cedar.field(legacyId).has("_valueConstraintRef"));

    ImportPlan allowed = plan(cedar, ledger, xml, ImportOptions.defaults().withAllowWidening(true));
    assertEquals(FieldAction.SUCCESSOR_AND_BIND, field(allowed, "7500061", "1").action);
  }

  @Test
  void incompatibleAnswerShapeRetainsTheField() throws Exception {
    FakeCedar cedar = cedar();
    String legacyId = cedar.seedLegacyField(FIELDS, "7500071", "1.0.0", "bibo:published",
        F.objectNode().put("requiredValue", false), "@value");
    String xml = Synthetic.export(Synthetic.cde("7500071", "1").domain(smoking("1")).xml());
    Ledger ledger = Ledger.inMemory();
    ImportPlan plan = plan(cedar, ledger, xml);
    assertEquals("existing-field-shape-incompatible", field(plan, "7500071", "1").reasonCode);
    assertEquals(legacyId, field(plan, "7500071", "1").existingId);
  }

  @Test
  void aChangedDomainVersionPublishesASuccessorRevisionAndLeavesOldBindings() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    String v1 = Synthetic.cde("7500081", "1").domain(smoking("1")).xml();
    apply(cedar, ledger, plan(cedar, ledger, Synthetic.export(v1)));
    String firstRevision = ledger.domain(new DomainKey("8500001", "1")).orElseThrow().constraintId();

    String v2 = Synthetic.cde("7500081", "2").domain(smoking("2").pv("04", "Unknown", "6510004")).xml();
    ImportPlan plan = plan(cedar, ledger, Synthetic.export(v1, v2));
    ImportPlan.DomainPlan revision = domain(plan, new DomainKey("8500001", "2"));
    assertEquals(DomainAction.REVISE, revision.action);
    assertEquals(firstRevision, revision.predecessorId);
    assertEquals("1.1.0", revision.newVersion);
    assertEquals(FieldAction.ALREADY_BOUND, field(plan, "7500081", "1").action);
    assertEquals(0, apply(cedar, ledger, plan).failures());

    String secondRevision = ledger.domain(new DomainKey("8500001", "2")).orElseThrow().constraintId();
    assertEquals(firstRevision, cedar.constraint(secondRevision).path("pav:previousVersion").asText());
    assertEquals("Smoking status (8500001v2)", cedar.constraint(secondRevision).path("schema:name").asText());
    assertEquals("1.0.0", fieldFor(cedar, "7500081", "1.0.0").at("/_valueConstraintRef/version").asText());
    assertEquals("1.1.0", fieldFor(cedar, "7500081", "2.0.0").at("/_valueConstraintRef/version").asText());
    assertEquals(4, fieldFor(cedar, "7500081", "2.0.0").at("/_valueConstraints/classes").size());
  }

  @Test
  void aConflictingBodyForAPublishedSourceVersionPublishesNothing() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    apply(cedar, ledger, plan(cedar, ledger, Synthetic.export(Synthetic.cde("7500091", "1").domain(smoking("1")).xml())));
    long writes = cedar.writes();

    String changed = Synthetic.export(Synthetic.cde("7500092", "1")
        .domain(smoking("1").pv("09", "Refused", "6510009")).xml());
    ImportPlan plan = plan(cedar, ledger, changed);
    ImportPlan.DomainPlan domain = domain(plan, new DomainKey("8500001", "1"));
    assertEquals(ImportPlan.DomainState.CONFLICT, domain.state);
    assertEquals("same-version-body-changed", domain.reasonCode);
    assertEquals(FieldAction.UNCONVERTED, field(plan, "7500092", "1").action);
    apply(cedar, ledger, plan);
    assertEquals(writes, cedar.writes());
    assertEquals(1, cedar.constraintCount());
  }

  @Test
  void anUnsupportedDomainRetainsTheExistingFieldAndCreatesNothing() throws Exception {
    FakeCedar cedar = cedar();
    String legacyId = cedar.seedLegacyField(FIELDS, "7500101", "1.0.0", "bibo:published",
        F.objectNode().put("temporalType", "xsd:date"), "@value", temporalUi("day"));
    ObjectNode before = cedar.field(legacyId).deepCopy();
    String xml = Synthetic.export(Synthetic.cde("7500101", "1")
        .domain(Synthetic.nonEnumerated("8500101", "1", "java.util.Date")).xml());
    Ledger ledger = Ledger.inMemory();
    ImportPlan plan = plan(cedar, ledger, xml);
    FieldPlan fieldPlan = field(plan, "7500101", "1");
    assertEquals(FieldAction.RETAIN, fieldPlan.action);
    assertEquals("domain-not-published:temporal-datatype-ambiguous", fieldPlan.reasonCode);
    apply(cedar, ledger, plan);
    assertEquals(0, cedar.constraintCount());
    assertEquals(before, cedar.field(legacyId));
  }

  @Test
  void aDraftFieldIsBoundInPlaceAndItsLocalSettingsSurvive() throws Exception {
    FakeCedar cedar = cedar();
    ObjectNode legacyRules = F.objectNode().put("requiredValue", true).put("maxLength", 16).put("minLength", 6);
    String draftId = cedar.seedLegacyField(FIELDS, "7500111", "1.0.0", "bibo:draft", legacyRules, "@value");
    String xml = Synthetic.export(Synthetic.cde("7500111", "1")
        .domain(Synthetic.nonEnumerated("8500111", "1", "CHARACTER").lengths("6", "16")).xml());
    Ledger ledger = Ledger.inMemory();
    ImportPlan plan = plan(cedar, ledger, xml);
    FieldPlan fieldPlan = field(plan, "7500111", "1");
    assertEquals(FieldAction.UPDATE_DRAFT, fieldPlan.action);
    assertEquals("SAME", fieldPlan.comparison);
    assertEquals(0, apply(cedar, ledger, plan).failures());
    ObjectNode bound = cedar.field(draftId);
    assertTrue(bound.at("/_valueConstraints/requiredValue").asBoolean());
    assertEquals(16, bound.at("/_valueConstraints/maxLength").asInt());
    assertEquals("bibo:published", bound.path("bibo:status").asText());
    assertEquals("1.0.0", bound.path("pav:version").asText());
    assertEquals("1.7.0", bound.path("schema:schemaVersion").asText());
    assertEquals(1, cedar.fieldCount(), "Binding a draft in place creates no successor");
    assertEquals(0, plan(cedar, ledger, xml).pendingWrites());
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Temporal

  static ObjectNode temporalUi(String granularity) {
    return F.objectNode().put("inputType", "temporal").put("temporalGranularity", granularity);
  }

  @Test
  void eachTemporalTypeIsPublishedAndBoundWithItsFieldLocalPresentation() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    String xml = Synthetic.export(
        Synthetic.cde("7600001", "1").name("Date of diagnosis")
            .domain(Synthetic.nonEnumerated("8600201", "1", "DATE").displayFormat("MM/DD/YYYY").lengths(null, "8"))
            .xml(),
        Synthetic.cde("7600002", "1").name("Time of dose")
            .domain(Synthetic.nonEnumerated("8600202", "1", "TIME").displayFormat("TIME (HR(24):MN)")).xml(),
        Synthetic.cde("7600003", "1").name("Specimen collection date and time")
            .domain(Synthetic.nonEnumerated("8600203", "1", "DATETIME")).xml());
    ImportPlan plan = plan(cedar, ledger, xml);
    assertEquals(3, plan.statistics.at("/domainKinds/TEMPORAL").asInt());
    assertEquals("temporal-field", field(plan, "7600001", "1").fieldType);
    assertEquals("MM/DD/YYYY", plan.toJson().at("/domains/0/source/displayFormat").asText(),
        "The source format stays in the plan");
    assertEquals("day", plan.toJson().at("/fields/0/fieldUi/temporalGranularity").asText());

    Applier.Result result = apply(cedar, ledger, plan);
    assertEquals(0, result.failures(), result.report().toPrettyString());
    String[][] cases = {{"7600001", "xsd:date", "day", null}, {"7600002", "xsd:time", "minute", "24h"},
        {"7600003", "xsd:dateTime", "second", "24h"}};
    for (String[] c : cases) {
      ObjectNode bound = fieldFor(cedar, c[0], "1.0.0");
      ObjectNode definition = cedar.constraint(bound.at("/_valueConstraintRef/id").asText());
      assertEquals(F.objectNode().put("datatype", c[1]), definition.get("_valueConstraints"),
          "The standalone definition holds exactly its datatype");
      assertEquals("1.0.0", bound.at("/_valueConstraintRef/version").asText());
      assertEquals(c[1], bound.at("/_valueConstraints/temporalType").asText(), "Projected as the ordinary type");
      assertFalse(bound.path("_valueConstraints").has("datatype"));
      assertFalse(bound.at("/_valueConstraints/requiredValue").asBoolean(true), "Local flags survive");
      assertEquals("temporal", bound.at("/_ui/inputType").asText());
      assertEquals(c[2], bound.at("/_ui/temporalGranularity").asText());
      if (c[3] == null) {
        assertFalse(bound.path("_ui").has("inputTimeFormat"));
        assertFalse(bound.path("_ui").has("timezoneEnabled"));
      } else {
        assertEquals(c[3], bound.at("/_ui/inputTimeFormat").asText());
        assertFalse(bound.at("/_ui/timezoneEnabled").asBoolean(true));
      }
      assertEquals("1.7.0", bound.path("schema:schemaVersion").asText());
      assertEquals("bibo:published", bound.path("bibo:status").asText());
    }

    long writes = cedar.writes();
    ImportPlan replay = plan(cedar, ledger, xml);
    assertEquals(0, replay.pendingWrites(), replay.toJson().toPrettyString());
    replay.fields.forEach(f -> assertEquals(FieldAction.ALREADY_BOUND, f.action));
    assertEquals(0, apply(cedar, ledger, replay).writes());
    assertEquals(writes, cedar.writes());
    assertTrue(Reconciler.reconcile(replay, Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger), ledger)
        .path("reconciled").asBoolean());
  }

  @Test
  void twoTemporalQuestionsShareOneDefinitionAndKeepTheirOwnWording() throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.inMemory();
    Synthetic.Domain visit = Synthetic.nonEnumerated("8600211", "1", "DATE").name("Visit date");
    String xml = Synthetic.export(
        Synthetic.cde("7600011", "1").name("Date of enrollment visit").question("When was the visit?")
            .domain(visit).xml(),
        Synthetic.cde("7600012", "1").name("Date of follow-up visit").question("When was the follow-up?")
            .domain(visit).xml());
    assertEquals(0, apply(cedar, ledger, plan(cedar, ledger, xml)).failures());
    assertEquals(1, cedar.constraintCount());
    ObjectNode a = fieldFor(cedar, "7600011", "1.0.0");
    ObjectNode b = fieldFor(cedar, "7600012", "1.0.0");
    assertEquals(a.get("_valueConstraintRef"), b.get("_valueConstraintRef"));
    assertEquals("When was the visit?", a.path("skos:prefLabel").asText());
    assertEquals("When was the follow-up?", b.path("skos:prefLabel").asText());
  }

  @Test
  void aPublishedLegacyTemporalFieldGainsABoundSuccessorAndKeepsItsLocalSettings() throws Exception {
    FakeCedar cedar = cedar();
    ObjectNode legacyRules = F.objectNode().put("requiredValue", true).put("temporalType", "xsd:time");
    legacyRules.putObject("defaultValue").put("@value", "08:00:00").put("@type", "xsd:time");
    ObjectNode ui = temporalUi("second").put("inputTimeFormat", "12h").put("timezoneEnabled", true);
    String legacyId = cedar.seedLegacyField(FIELDS, "7600021", "1.0.0", "bibo:published", legacyRules, "@value", ui);
    ObjectNode before = cedar.field(legacyId).deepCopy();
    String xml = Synthetic.export(Synthetic.cde("7600021", "1")
        .domain(Synthetic.nonEnumerated("8600221", "1", "TIME").displayFormat("hh:mm")).xml());
    Ledger ledger = Ledger.inMemory();

    ImportPlan plan = plan(cedar, ledger, xml);
    FieldPlan fieldPlan = field(plan, "7600021", "1");
    assertEquals(FieldAction.SUCCESSOR_AND_BIND, fieldPlan.action, plan.toJson().toPrettyString());
    assertEquals("SAME", fieldPlan.comparison);
    assertTrue(plan.findings.stream().anyMatch(f -> f.code().equals("temporal-presentation-kept")));
    assertEquals(0, apply(cedar, ledger, plan).failures());

    assertEquals(before, cedar.field(legacyId), "The published legacy revision is untouched");
    ObjectNode successor = fieldFor(cedar, "7600021", "1.0.1");
    assertEquals("xsd:time", successor.at("/_valueConstraints/temporalType").asText());
    assertTrue(successor.at("/_valueConstraints/requiredValue").asBoolean());
    assertEquals("08:00:00", successor.at("/_valueConstraints/defaultValue/@value").asText(), "The default stays");
    assertEquals(ui, successor.get("_ui"), "Presentation stays local; the display format does not override it");
    assertEquals(0, plan(cedar, ledger, xml).pendingWrites());
  }

  @Test
  void aDraftLegacyTemporalFieldIsBoundInPlace() throws Exception {
    FakeCedar cedar = cedar();
    String draftId = cedar.seedLegacyField(FIELDS, "7600031", "1.0.0", "bibo:draft",
        F.objectNode().put("requiredValue", false).put("temporalType", "xsd:dateTime"), "@value",
        temporalUi("minute").put("inputTimeFormat", "24h").put("timezoneEnabled", false));
    String xml = Synthetic.export(Synthetic.cde("7600031", "1")
        .domain(Synthetic.nonEnumerated("8600231", "1", "DATE/TIME")).xml());
    Ledger ledger = Ledger.inMemory();
    ImportPlan plan = plan(cedar, ledger, xml);
    assertEquals(FieldAction.UPDATE_DRAFT, field(plan, "7600031", "1").action);
    assertEquals(0, apply(cedar, ledger, plan).failures());
    ObjectNode bound = cedar.field(draftId);
    assertEquals("xsd:dateTime", bound.at("/_valueConstraints/temporalType").asText());
    assertEquals("minute", bound.at("/_ui/temporalGranularity").asText());
    assertNotNull(bound.at("/_valueConstraintRef/id").asText(null));
    assertEquals(1, cedar.fieldCount());
  }

  @Test
  void incompatibleExistingFieldsAreRetainedEvenWhenWideningIsAllowed() throws Exception {
    FakeCedar cedar = cedar();
    // A text field, a field of another temporal type, a temporal field whose granularity a date cannot show, a
    // field with no temporal traits at all, and a temporal field for a string domain.
    String text = cedar.seedLegacyField(FIELDS, "7600041", "1.0.0", "bibo:published",
        F.objectNode().put("maxLength", 10), "@value", F.objectNode().put("inputType", "textfield"));
    String dateTime = cedar.seedLegacyField(FIELDS, "7600042", "1.0.0", "bibo:published",
        F.objectNode().put("temporalType", "xsd:dateTime"), "@value", temporalUi("second"));
    String minute = cedar.seedLegacyField(FIELDS, "7600043", "1.0.0", "bibo:published",
        F.objectNode().put("temporalType", "xsd:date"), "@value", temporalUi("minute"));
    String bare = cedar.seedLegacyField(FIELDS, "7600044", "1.0.0", "bibo:published",
        F.objectNode().put("requiredValue", false), "@value");
    String temporalForText = cedar.seedLegacyField(FIELDS, "7600045", "1.0.0", "bibo:published",
        F.objectNode().put("temporalType", "xsd:date"), "@value", temporalUi("day"));
    Synthetic.Domain date = Synthetic.nonEnumerated("8600241", "1", "DATE");
    String xml = Synthetic.export(
        Synthetic.cde("7600041", "1").domain(date).xml(),
        Synthetic.cde("7600042", "1").domain(date).xml(),
        Synthetic.cde("7600043", "1").domain(date).xml(),
        Synthetic.cde("7600044", "1").domain(date).xml(),
        Synthetic.cde("7600045", "1").domain(Synthetic.nonEnumerated("8600242", "1", "CHARACTER")).xml());
    Ledger ledger = Ledger.inMemory();
    ImportPlan plan = plan(cedar, ledger, xml, ImportOptions.defaults().withAllowWidening(true));
    assertEquals("existing-field-shape-incompatible", field(plan, "7600041", "1").reasonCode);
    assertEquals("existing-field-shape-incompatible", field(plan, "7600042", "1").reasonCode);
    assertEquals("existing-field-presentation-incompatible", field(plan, "7600043", "1").reasonCode);
    assertEquals("existing-field-shape-incompatible", field(plan, "7600044", "1").reasonCode);
    assertEquals("existing-field-shape-incompatible", field(plan, "7600045", "1").reasonCode);
    plan.fields.forEach(f -> assertEquals(FieldAction.RETAIN, f.action));
    int fields = cedar.fieldCount();
    assertEquals(0, apply(cedar, ledger, plan).failures());
    assertEquals(fields, cedar.fieldCount(), "No successor is created for a retained field");
    for (String id : List.of(text, dateTime, minute, bare, temporalForText)) {
      assertFalse(cedar.field(id).has("_valueConstraintRef"));
    }
  }

  @Test
  void bindingStripsInlineTemporalRulesAndKeepsPresentationAndDefault() {
    ObjectNode legacy = F.objectNode();
    legacy.put("schema:schemaVersion", "1.6.0");
    legacy.set("_ui", temporalUi("day"));
    ObjectNode rules = legacy.putObject("_valueConstraints").put("requiredValue", true)
        .put("temporalType", "xsd:date").put("datatype", "xsd:date");
    rules.putObject("defaultValue").put("@value", "2020-01-01");
    ObjectNode bound = Applier.bind(legacy, "https://repo.example.org/value-constraints/1", "1.0.0");
    assertFalse(bound.path("_valueConstraints").has("temporalType"), "No inline rule beside the reference");
    assertFalse(bound.path("_valueConstraints").has("datatype"));
    assertTrue(bound.at("/_valueConstraints/requiredValue").asBoolean());
    assertEquals("2020-01-01", bound.at("/_valueConstraints/defaultValue/@value").asText());
    assertEquals(temporalUi("day"), bound.get("_ui"));
    assertEquals("1.7.0", bound.path("schema:schemaVersion").asText());
  }

  @Test
  void theBindingProofRejectsAnotherFieldFamilyAndAPresentationTheTypeCannotShow() {
    DomainMapping date = DomainMapperTest.map(Synthetic.nonEnumerated("8600251", "1", "DATE"));
    ObjectNode temporal = F.objectNode();
    temporal.set("_ui", temporalUi("day"));
    assertTrue(Applier.familyProblems(temporal, date).isEmpty());
    ObjectNode text = F.objectNode();
    text.putObject("_ui").put("inputType", "textfield");
    assertEquals(1, Applier.familyProblems(text, date).size());
    temporal.set("_ui", temporalUi("hour"));
    assertEquals(1, Applier.familyProblems(temporal, date).size());
    DomainMapping string = DomainMapperTest.map(Synthetic.nonEnumerated("8600252", "1", "CHARACTER"));
    assertEquals(1, Applier.familyProblems(temporal, string).size());
    assertTrue(Applier.familyProblems(text, string).isEmpty());
  }

  @Test
  void theServerContractRefusesMixedRulesWrongFamiliesAndExtraTemporalRules() throws Exception {
    FakeCedar cedar = cedar();
    String id = Checks.present(cedar.createValueConstraint(CONSTRAINTS,
        "type: \"value-constraint\"\nname: \"D\"\ndescription: \"D\"\ndatatype: \"xsd:date\"\n").id(),
        "the identifier of the created value constraint");
    cedar.publishValueConstraint(id, "1.0.0", cedar.getValueConstraint(id).etag());
    String reference = "constraint:\n  id: \"" + id + "\"\n  version: \"1.0.0\"\n";
    assertRefused(() -> cedar.createField(FIELDS, "type: \"temporal-field\"\nname: \"F\"\n" + reference));
    assertEquals("xsd:date", cedar.createField(FIELDS, "type: \"temporal-field\"\nname: \"F\"\ngranularity: \"day\"\n" + reference)
        .body().at("/_valueConstraints/temporalType").asText());
    assertRefused(() -> cedar.createField(FIELDS,
        "type: \"temporal-field\"\nname: \"F\"\ngranularity: \"day\"\ndatatype: \"xsd:date\"\n" + reference));
    assertRefused(() -> cedar.createField(FIELDS, "type: \"text-field\"\nname: \"F\"\n" + reference));
    assertRefused(() -> cedar.createValueConstraint(CONSTRAINTS,
        "type: \"value-constraint\"\nname: \"D\"\ndatatype: \"xsd:date\"\nminLength: 1\n"));
    assertRefused(() -> cedar.createValueConstraint(CONSTRAINTS,
        "type: \"value-constraint\"\nname: \"D\"\ndatatype: \"xsd:Date\"\n"));
  }

  private interface Call {
    void run() throws Exception;
  }

  private static void assertRefused(Call call) {
    try {
      call.run();
    } catch (org.metadatacenter.cadsr.ingestor.direct.cedar.CedarCallException e) {
      assertEquals(400, e.status());
      return;
    } catch (Exception e) {
      throw new AssertionError(e);
    }
    throw new AssertionError("The call was accepted");
  }

  @Test
  void rollbackReportListsEveryArtifactTheRunCreated() throws Exception {
    FakeCedar cedar = cedar();
    String legacyId = cedar.seedLegacyField(FIELDS, "7500121", "1.0.0", "bibo:published",
        F.objectNode().put("requiredValue", false), "@id");
    String xml = Synthetic.export(Synthetic.cde("7500121", "1").domain(smoking("1")).xml(),
        Synthetic.cde("7500122", "1").domain(smoking("1")).xml());
    Ledger ledger = Ledger.inMemory();
    assertEquals(0, apply(cedar, ledger, plan(cedar, ledger, xml)).failures());
    JsonNode rollback = Reconciler.rollback(ledger);
    assertEquals(1, rollback.path("fieldSuccessors").size(), rollback.toPrettyString());
    assertEquals(legacyId, rollback.at("/fieldSuccessors/0/predecessorId").asText());
    assertEquals(1, rollback.path("fieldsCreated").size());
    assertEquals(ledger.field("7500122", "1").orElseThrow().fieldId(),
        rollback.at("/fieldsCreated/0/fieldId").asText());
    assertEquals(ledger.domain(new DomainKey("8500001", "1")).orElseThrow().constraintId(),
        rollback.at("/constraints/0/constraintId").asText());
  }
}
