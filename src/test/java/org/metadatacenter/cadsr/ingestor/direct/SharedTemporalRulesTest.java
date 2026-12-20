package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.apply.Applier;
import org.metadatacenter.cadsr.ingestor.direct.mapping.Canonical;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.mapping.RuleComparator;
import org.metadatacenter.cadsr.ingestor.direct.mapping.TemporalFields;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.*;

class SharedTemporalRulesTest {
  private static final ImportOptions SHARED = ImportOptions.defaults().withTemporalRules(true);

  private static Synthetic.Domain clock() {
    return Synthetic.nonEnumerated("8700621", "1", "TIME").displayFormat("TIME (HR(24):MN)")
        .lengths("4", "4").decimals("0");
  }

  @Test void rulesMoveButClocksRemainLocal() throws Exception {
    var api = cedar();
    var ledger = Ledger.inMemory();
    var xml = Synthetic.export(Synthetic.cde("7100001", "1").domain(clock()).xml(),
        Synthetic.cde("7100002", "1").domain(Synthetic.nonEnumerated("8700622", "1", "DATE")).xml(),
        Synthetic.cde("7100003", "1").domain(Synthetic.nonEnumerated("8700623", "1", "DATETIME")).xml());
    var plan = plan(api, ledger, xml, SHARED);
    assertEquals(0, apply(api, ledger, plan).failures());
    for (var f : plan.fields) {
      var field = fieldFor(api, f.cdePublicId, "1.0.0");
      var definition = api.constraint(field.at("/_valueConstraintRef/id").asText()).required("_valueConstraints");
      var rules = field.required("_valueConstraints");
      var ui = field.required("_ui");
      assertEquals(definition.required("datatype"), rules.required("temporalType"));
      assertEquals(definition.required("granularity"), rules.required("temporalGranularity"));
      assertFalse(ui.has("temporalGranularity") || ui.has("timezoneEnabled"));
      if ("7100002".equals(f.cdePublicId)) {
        assertEquals("day", definition.path("granularity").asText());
        assertFalse(definition.has("timezoneEnabled") || rules.has("timezoneEnabled") || ui.has("inputTimeFormat"));
      } else {
        assertEquals("24h", ui.path("inputTimeFormat").asText());
        assertFalse(definition.path("timezoneEnabled").asBoolean(true));
        assertEquals(definition.required("timezoneEnabled"), rules.required("timezoneEnabled"));
      }
    }
    assertEquals(0, plan(api, Ledger.inMemory(), xml, SHARED).pendingWrites());
    var clock = fieldFor(api, "7100001", "1.0.0");
    var mapping = plan.domains.get(0).mapping;
    assertEquals("minute", clock.at("/_valueConstraints/temporalGranularity").asText());
    assertEquals(RuleComparator.Verdict.SAME, RuleComparator.compare(clock.get("_valueConstraints"), mapping).verdict());
    var forged = clock.withObject("/_valueConstraints").deepCopy().put("timezoneEnabled", true);
    assertEquals(RuleComparator.Verdict.CHANGED, RuleComparator.compare(forged, mapping).verdict());
    clock.withObject("/_ui").put("timezoneEnabled", false);
    assertTrue(Applier.familyProblems(clock, mapping).isEmpty());
    clock.withObject("/_ui").put("timezoneEnabled", true);
    var conflict = field(plan(api, ledger, xml, SHARED), "7100001", "1");
    assertEquals("existing-field-presentation-incompatible", conflict.reasonCode);
    assertTrue(String.valueOf(conflict.reasonDetail).contains("_valueConstraints.timezoneEnabled and _ui.timezoneEnabled"));
    assertFalse(Applier.familyProblems(clock, mapping).isEmpty());
    clock.withObject("/_ui").remove("timezoneEnabled");
    clock.withObject("/_valueConstraints").remove("timezoneEnabled");
    assertFalse(Applier.familyProblems(clock, mapping).isEmpty());
  }

  @Test void precisionAndZoneParticipateInIdentity() throws Exception {
    var xml = Synthetic.export(Synthetic.cde("7100001", "1").domain(clock()).xml(),
        Synthetic.cde("7100002", "1").domain(Synthetic.nonEnumerated("8700621", "1", "TIME")).xml());
    var conflict = plan(cedar(), Ledger.inMemory(), xml, SHARED);
    assertEquals("conflicting-domain-records", conflict.domains.get(0).reasonCode);
    assertEquals(0, conflict.pendingWrites());
    var rules = conflict.domains.get(0).mapping.mappedRules();
    var digest = Canonical.ruleDigest(rules);
    for (var other : List.of(rules.deepCopy().put("timezoneEnabled", true), rules.deepCopy().without("timezoneEnabled"))) {
      assertNotEquals(digest, Canonical.ruleDigest(other));
    }
    assertTrue(TemporalFields.allowsGranularity("xsd:dateTime", "day"));
    assertFalse(TemporalFields.allowsGranularity("xsd:date", "hour"));
  }

  @Test void oldBindingIsNeverSilentlyMigrated() throws Exception {
    var api = cedar();
    var ledger = Ledger.inMemory();
    var xml = Synthetic.export(Synthetic.cde("7100001", "1").domain(clock()).xml());
    assertEquals(0, apply(api, ledger, plan(api, ledger, xml)).failures());
    var before = fieldFor(api, "7100001", "1.0.0").deepCopy();
    for (var state : List.of(ledger, Ledger.inMemory())) {
      var plan = plan(api, state, xml, SHARED.withAllowWidening(true));
      assertEquals(0, plan.pendingWrites());
      assertFalse(plan.fields.get(0).writes());
    }
    assertEquals(before, fieldFor(api, "7100001", "1.0.0"));
  }
}
