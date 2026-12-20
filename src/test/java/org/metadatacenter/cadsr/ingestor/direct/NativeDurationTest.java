package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.apply.Applier;
import org.metadatacenter.cadsr.ingestor.direct.mapping.DomainMapper;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.mapping.RuleComparator;
import org.metadatacenter.cadsr.ingestor.direct.model.ConstraintKind;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.*;

class NativeDurationTest {
  private static final ImportOptions NATIVE = ImportOptions.defaults().withDuration(true);
  private static final String TYPE = "ISO21090PQTIMEv1.0";
  private static final JsonNodeFactory F = JsonNodeFactory.instance;

  private static Synthetic.Domain duration() {
    return Synthetic.nonEnumerated("2848092", "1", TYPE);
  }

  private static String export() {
    return Synthetic.export(Synthetic.cde("7700001", "1").domain(duration()).name("First").definition("A").xml(),
        Synthetic.cde("7700002", "2").domain(duration()).name("Second").definition("B").xml());
  }

  @Test void reviewedRevisionOnly() {
    assertThrows(IllegalArgumentException.class, () -> NATIVE.withDurationText(true));
    assertFalse(NATIVE.withDuration(false).toJson().has("duration"));
    var mapper = new DomainMapper(NATIVE.withIncludeRetiredCodes(false).withLargeListThreshold(2)
        .withAllowWidening(true).withSeparateCodeMeanings(true));
    assertEquals(ConstraintKind.DURATION, mapper.map(DomainMapperTest.domain(duration())).kind());
    for (var other : List.of(Synthetic.nonEnumerated("2719039", "1", "TIME").unit("min").lengths(null, "8"),
        Synthetic.nonEnumerated("2848092", "2", TYPE), Synthetic.nonEnumerated("8800000", "1", TYPE),
        duration().datatype("HL7PQTIMEv3"), duration().unit("days"), duration().displayFormat("hh:mm"),
        duration().pv("A", "One", "123"), duration().range("0", null), duration().range(null, "23"),
        duration().decimals("1"), duration().lengths("1", null), duration().lengths(null, "10"))) {
      assertFalse(mapper.map(DomainMapperTest.domain(other)).isMapped());
    }
  }

  @Test void oneUnrestrictedPublishedRevisionAndTwoIndependentFields() throws Exception {
    var api = cedar();
    var ledger = Ledger.inMemory();
    var plan = plan(api, ledger, export(), NATIVE);
    assertEquals(1, plan.domains.size());
    assertEquals(0, apply(api, ledger, plan).failures());
    assertEquals(1, api.constraints().size());
    var a = fieldFor(api, "7700001", "1.0.0");
    var b = fieldFor(api, "7700002", "2.0.0");
    assertEquals("First (7700001)", a.path("schema:name").asText());
    assertEquals("B", b.path("schema:description").asText());
    var ref = a.required("_valueConstraintRef");
    assertEquals(ref, b.required("_valueConstraintRef"));
    var definition = api.constraint(ref.required("id").asText());
    assertEquals("bibo:published", definition.path("bibo:status").asText());
    assertEquals(definition.required("pav:version"), ref.required("version"));
    assertEquals(F.objectNode().put("datatype", "xsd:duration"), definition.required("_valueConstraints"));
    for (var field : List.of(a, b)) {
      assertEquals("1.7.0", field.path("schema:schemaVersion").asText());
      assertEquals(F.objectNode().put("inputType", "duration"), field.required("_ui"));
      assertEquals(F.objectNode().put("durationType", "xsd:duration").put("requiredValue", false)
          .put("multipleChoice", false), field.required("_valueConstraints"));
    }
    for (var state : List.of(ledger, Ledger.inMemory())) {
      var replay = plan(api, state, export(), NATIVE);
      assertEquals(0, replay.pendingWrites());
      assertEquals(0, apply(api, state, replay).writes());
    }
    var mapping = plan.domains.get(0).mapping;
    assertEquals(RuleComparator.Verdict.SAME, RuleComparator.compare(a.get("_valueConstraints"), mapping).verdict());
    assertEquals(RuleComparator.Verdict.CHANGED, RuleComparator.compare(F.objectNode(), mapping).verdict());
    for (var key : List.of("minValue", "maxValue", "coarsestGranularity", "finestGranularity", "regex",
        "temporalGranularity", "timezoneEnabled", "numberType", "durationType")) {
      var forged = a.withObject("/_valueConstraints").deepCopy().put(key, "unexpected");
      assertFalse(RuleComparator.verifyProjection(forged, mapping).isEmpty());
    }
    a.withObject("/_valueConstraints").remove("durationType");
    b.withObject("/_ui").put("inputTimeFormat", "24h");
    var drift = plan(api, ledger, export(), NATIVE.withAllowWidening(true));
    assertEquals("duration-review-required", field(drift, "7700001", "1").reasonCode);
    assertEquals("existing-field-shape-incompatible", field(drift, "7700002", "2").reasonCode);
    assertFalse(Applier.familyProblems(b, mapping).isEmpty());
  }

  @Test void retainHistoricalClocksAndTextEvenWithWidening() throws Exception {
    var api = cedar();
    api.seedLegacyField(FIELDS, "7700001", "1.0.0", "bibo:published", F.objectNode().put("temporalType", "xsd:time"),
        "@value", temporalUi("second").put("inputTimeFormat", "24h").put("timezoneEnabled", false));
    api.seedLegacyField(FIELDS, "7700002", "2.0.0", "bibo:draft", F.objectNode().put("regex", ".*"), "@value");
    var plan = plan(api, Ledger.inMemory(), export(), NATIVE.withAllowWidening(true));
    assertTrue(plan.fields.stream().noneMatch(f -> f.writes()));
    assertEquals("xsd:time", fieldFor(api, "7700001", "1.0.0").at("/_valueConstraints/temporalType").asText());
  }

  @Test void aPublishedTextTrialCannotBeReusedAsNative() throws Exception {
    var api = cedar();
    var ledger = Ledger.inMemory();
    var text = ImportOptions.defaults().withDurationText(true);
    assertEquals(0, apply(api, ledger, plan(api, ledger, export(), text)).failures());
    for (var state : List.of(ledger, Ledger.inMemory())) {
      var nativePlan = plan(api, state, export(), NATIVE.withAllowWidening(true));
      assertEquals(0, nativePlan.pendingWrites());
      assertTrue(nativePlan.fields.stream().noneMatch(f -> f.writes()));
    }
    assertTrue(fieldFor(api, "7700001", "1.0.0").required("_valueConstraints").has("regex"));
  }
}
