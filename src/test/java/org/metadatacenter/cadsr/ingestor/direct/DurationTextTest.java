package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.mapping.DomainMapper;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.mapping.RuleComparator;
import org.metadatacenter.cadsr.ingestor.direct.model.ConstraintKind;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.*;
import static org.metadatacenter.cadsr.ingestor.direct.mapping.RuleComparator.Verdict.*;

class DurationTextTest {
  private static final ImportOptions TEXT = ImportOptions.defaults().withDurationText(true);
  private static final String DATATYPE = "ISO21090PQTIMEv1.0";

  private static Synthetic.Domain duration() {
    return Synthetic.nonEnumerated("2848092", "1", DATATYPE);
  }

  private static DomainMapping map(Synthetic.Domain domain) {
    return new DomainMapper(TEXT).map(DomainMapperTest.domain(domain));
  }

  private static String export() {
    return Synthetic.export(Synthetic.cde("7700001", "1").domain(duration()).xml(),
        Synthetic.cde("7700002", "1").domain(duration()).xml());
  }

  @Test void durationTextIsExplicitAndScopedToTheReviewedDomain() {
    assertEquals("temporal-duration-unsupported", DomainMapperTest.map(duration()).reasonCode());
    assertFalse(TEXT.withDurationText(false).toJson().has("durationText"));
    assertTrue(TEXT.withSeparateCodeMeanings(true).withLargeListThreshold(2).withIncludeRetiredCodes(false)
        .withAllowWidening(true).toJson().path("durationText").asBoolean());
    for (var other : List.of(Synthetic.nonEnumerated("8800000", "1", DATATYPE),
        Synthetic.nonEnumerated("2848092", "2", DATATYPE), duration().datatype("HL7PQTIMEv3"),
        duration().unit("days"), duration().displayFormat("hh:mm"), duration().pv("A", "One", "123"),
        duration().range("0", null), duration().range(null, "23"), duration().decimals("1"),
        duration().lengths("1", null), duration().lengths(null, "10"))) {
      assertEquals("temporal-duration-unsupported", map(other).reasonCode());
    }
  }

  @Test void sourceExamplesAndCompoundDurationsArePreservedWithoutAnAssumedUnit() {
    var mapping = map(duration());
    assertEquals(ConstraintKind.STRING, mapping.kind());
    assertNull(mapping.fieldUi());
    assertTrue(DomainMapperTest.findingCodes(mapping).contains("duration-text-profile"));
    var rules = mapping.mappedRules();
    assertEquals(2, rules.size());
    assertEquals("xsd:string", rules.path("datatype").asText());
    var pattern = Pattern.compile(rules.required("regex").asText());
    for (String s : List.of("2 days", "2 months", "6 weeks", "90 days", "17 minutes", "1 day, 2 hours",
        "30 hours", "1.5 hours", "0 seconds", "2 years, 1 month, 3 days", "250 milliseconds")) {
      assertTrue(pattern.matcher(s).matches(), s);
    }
    for (String s : List.of("", "2", "-1 hour", "2 m", "1 day,", "2 hours 4", "1. hours", "year",
        "1 mg", "1 day, 2", "12:30:00", "2026-07-01", "P1D", "hours 23", "1 hour ago")) {
      assertFalse(pattern.matcher(s).matches(), s);
    }
  }

  @Test void compareAndCheckTheActualProjectedPattern() {
    var mapping = map(duration());
    var rules = JsonNodeFactory.instance.objectNode();
    assertEquals(NARROWED, RuleComparator.compare(rules, mapping).verdict());
    assertFalse(RuleComparator.verifyProjection(rules, mapping).isEmpty());
    rules.set("regex", mapping.mappedRules().required("regex"));
    assertEquals(SAME, RuleComparator.compare(rules, mapping).verdict());
    assertTrue(RuleComparator.verifyProjection(rules, mapping).isEmpty());
    rules.put("regex", ".*");
    assertEquals(CHANGED, RuleComparator.compare(rules, mapping).verdict());
    assertFalse(RuleComparator.verifyProjection(rules, mapping).isEmpty());
  }

  @Test void shareAndRecoverOneDefinitionAndDetectPatternLoss() throws Exception {
    var api = cedar();
    var ledger = Ledger.inMemory();
    var plan = plan(api, ledger, export(), TEXT);
    assertEquals(1, plan.domains.size());
    assertEquals("text-field", plan.fields.get(0).fieldType);
    assertEquals("quantity-text-v1", plan.toJson().at("/domains/0/source/durationProfile").asText());
    assertEquals(DATATYPE, plan.toJson().at("/domains/0/source/datatype").asText());
    assertEquals(0, apply(api, ledger, plan).failures());
    assertEquals(1, api.constraints().size());
    var a = fieldFor(api, "7700001", "1.0.0");
    var b = fieldFor(api, "7700002", "1.0.0");
    assertEquals(a.required("_valueConstraintRef"), b.required("_valueConstraintRef"));
    assertEquals(map(duration()).mappedRules().required("regex"), a.at("/_valueConstraints/regex"));
    assertFalse(a.path("_valueConstraints").has("temporalType"));
    assertEquals(0, plan(api, ledger, export(), TEXT).pendingWrites());
    assertEquals(0, plan(api, Ledger.inMemory(), export(), TEXT).pendingWrites());
    a.withObject("/_valueConstraints").remove("regex");
    var drift = plan(api, ledger, export(), TEXT.withAllowWidening(true));
    assertEquals("duration-review-required", field(drift, "7700001", "1").reasonCode);
    assertEquals(0, drift.pendingWrites());
  }

  @Test void existingClocksAndUnboundTextAreNeverReinterpreted() throws Exception {
    var api = cedar();
    var clock = JsonNodeFactory.instance.objectNode().put("temporalType", "xsd:time");
    api.seedLegacyField(FIELDS, "7700001", "1.0.0", "bibo:published", clock, "@value",
        temporalUi("second").put("inputTimeFormat", "24h").put("timezoneEnabled", false));
    api.seedLegacyField(FIELDS, "7700002", "1.0.0", "bibo:draft", JsonNodeFactory.instance.objectNode(), "@value");
    var plan = plan(api, Ledger.inMemory(), export(), TEXT.withAllowWidening(true));
    assertEquals("existing-field-shape-incompatible", field(plan, "7700001", "1").reasonCode);
    assertEquals("duration-review-required", field(plan, "7700002", "1").reasonCode);
  }
}
