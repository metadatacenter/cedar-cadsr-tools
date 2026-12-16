package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.mapping.DomainMapper;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;
import org.metadatacenter.cadsr.ingestor.direct.plan.Planner;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import org.jspecify.annotations.Nullable;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.metadatacenter.cadsr.ingestor.direct.DomainMapperTest.*;

class CodeCollisionTest {
  private static final String VD = "8510001";

  private static Synthetic.Domain start() {
    return Synthetic.enumerated(VD, "1");
  }

  private static Synthetic.Domain retired(String date) {
    return start().pv("01", "Old", "311", "1", "C11", date);
  }

  private static DomainMapping fromXml(String xml) {
    var source = CadsrXmlReader.readXml("file.xml", Synthetic.export(xml));
    return new DomainMapper(ImportOptions.defaults()).map(Checks.present(source.cdes().get(0).valueDomain(),
        "the value domain of the exported data element"));
  }

  private static void blocked(String decision, DomainMapping m) {
    assertEquals("ambiguous-code", m.reasonCode());
    assertTrue(m.hasCodeCollisions());
    assertEquals(decision, source(m).at("/codeCollisions/0/decision").asText());
    assertTrue(m.entries().isEmpty());
    assertNull(m.rules());
  }

  @Test void onlyCurrentLabelProjectsButEveryRowSurvivesInTheHistory() {
    for (boolean keepRetired : List.of(true, false)) {
      var input = retired("12/31/2021 0:0:0").pv("01", "New", "312").pv("1", "One", "313");
      var m = new DomainMapper(ImportOptions.defaults().withIncludeRetiredCodes(keepRetired)).map(domain(input));
      assertEquals(List.of("01", "1"), codes(m));
      var answer = m.entries().get(0);
      assertEquals("New", answer.label());
      assertEquals("312", answer.valueMeaningId());
      assertEquals(1, answer.sourceOrder());
      assertFalse(answer.retired());
      assertTrue(answer.legacyValueIds().isEmpty());
      var collision = source(m).at("/codeCollisions/0");
      assertEquals("sole-current", collision.get("decision").asText());
      assertEquals(2, collision.get("rows").size());
      assertTrue(collision.at("/rows/0/retired").asBoolean());
      assertEquals("311", collision.at("/rows/0/valueMeaningId").asText());
      assertFalse(collision.at("/rows/1/retired").asBoolean());
      assertEquals("312", collision.at("/rows/1/valueMeaningId").asText());
      var reverse = map(start().pv("01", "New", "312").pv("01", "Old", "311", "1", "C11", "2021-12-31")
          .pv("1", "One", "313"));
      assertEquals(m.ruleDigest(), reverse.ruleDigest());
    }
  }

  @Test void sharedDisplayHasNoPrivilegedSourceMeaning() {
    var m = map(start().pv("Yes", "YES", "311", "1", "C11", null).pv("Yes", "Yes", "312", "1", "C11", null));
    var answer = m.entries().get(0);
    assertEquals("Yes", answer.label());
    assertNull(answer.valueMeaningId());
    assertNull(answer.valueMeaningVersion());
    assertNull(answer.meaningDescription());
    assertTrue(answer.legacyValueIds().isEmpty());
    assertEquals("shared-display", source(m).at("/codeCollisions/0/decision").asText());
    var other = map(start().pv("Y", "yes", "312", "1", "C11", null).pv("Y", "Yes", "311", "1", "C11", null));
    assertEquals("Yes", other.entries().get(0).label());
  }

  @Test void neverChooseByRecencyOrAssumeMissingIdentityOrDates() {
    for (String date : List.of("2019-12-01", "2021-02-29", "2021", "2/30/2024 1:0:0")) {
      blocked("invalid-dates", map(retired(date).pv("01", "New", "312")));
    }
    blocked("no-current-meaning", map(retired("2021-01-01").pv("01", "New", "312", "1", "C12", "2023-01-01")));
    blocked("missing-meaning-identity", map(retired("2021-01-01").pv("01", "New", null, "1", "C12", null)));
    blocked("missing-meaning-identity", map(retired("2021-01-01").pv("01", "New", "312", null, "C12", null)));
    blocked("missing-current-label", map(retired("2021-01-01").pv("01", null, "312")));
  }

  @Test void equalLabelsAloneAndPartialMappingsNeverJustifyCombiningMeanings() {
    String denied = "different-or-missing-concepts";
    blocked(denied, map(start().pv("Y", "Yes", "311").pv("Y", "Yes", "312")));
    for (@Nullable String concept : new @Nullable String[]{null, "C11,C12", "C11:", "C11,C12,"}) {
      blocked(denied, map(start().pv("Y", "Yes", "311", "1", concept, null)
          .pv("Y", "Yes", "312", "1", concept, null)));
    }
    var same = start().pv("Y", "Yes", "311", "1", "C11", null).pv("Y", "Yes", "312", "1", "C11", null);
    String xml = Synthetic.cde("7110011", "1").domain(same).xml();
    blocked(denied, fromXml(xml.replaceFirst("NCI Thesaurus", "Other")));
    blocked(denied, fromXml(xml.replaceFirst("<VMPUBLICID>",
        "<MEANINGCONCEPTDISPLAYORDER>1</MEANINGCONCEPTDISPLAYORDER><VMPUBLICID>")));
  }

  @Test void oneUnresolvedGroupBlocksEveryMemberAndStillReportsTheOtherGroups() {
    var m = map(start().pv("1", "Unable", "311").pv("1", "Difficult", "312")
        .pv("2", "Old", "313", "1", "C13", "2022-01-01").pv("2", "New", "314").pv("3", "Ordinary", "315"));
    blocked("different-current-labels", m);
    assertEquals("sole-current", source(m).at("/codeCollisions/1/decision").asText());
  }

  private static ImportPlan.DomainState state(Synthetic.Domain first, Synthetic.Domain second) {
    String xml = Synthetic.export(Synthetic.cde("7110011", "1").domain(first).xml(),
        Synthetic.cde("7110012", "1").domain(second).xml());
    var plan = new Planner(ImportOptions.defaults()).plan(CadsrXmlReader.readXml("file.xml", xml),
        Inventory.offline(), Ledger.inMemory());
    return ApplierTest.domain(plan, new DomainKey(VD, "1")).state;
  }

  @Test void duplicateDomainRecordsMustAgreeOnHistoryEvenWhenThePublicRulesMatch() {
    var original = retired("2022-01-01").pv("01", "New", "312");
    assertEquals(ImportPlan.DomainState.CONFLICT, state(original, start().pv("01", "New", "312")));
    assertEquals(ImportPlan.DomainState.CONFLICT, state(original, retired("2023-01-01").pv("01", "New", "312")));
    assertEquals(ImportPlan.DomainState.MAPPED, state(original, start().pv("01", "New", "312")
        .pv("01", "Old", "311", "1", "C11", "2022-01-01")));
  }

  @Test void compoundMappingsNeedAnUnambiguousPositionAndOriginForEveryComponent() {
    String xml = Synthetic.cde("7110011", "1").domain(start().pv("A", "Result", "11", "1", "C11,C12", null)
        .pv("A", "Result", "12", "1", "C11,C12", null)).xml()
        .replace("NCI Thesaurus", "NCI Thesaurus, NCI Thesaurus");
    for (String positions : List.of("", "0", "0,0", "1,2", "0,foo")) {
      blocked("different-or-missing-concepts", fromXml(withOrder(xml, positions)));
    }
    assertTrue(fromXml(withOrder(xml, "0, 1")).isMapped());
    assertTrue(fromXml(withOrder(xml, "1, 0")).isMapped());
    blocked("different-or-missing-concepts", fromXml(withOrder(xml, "0, 1").replaceFirst("0, 1", "1, 0")));
  }

  private static String withOrder(String xml, String order) {
    return xml.replace("<VMPUBLICID>", "<MEANINGCONCEPTDISPLAYORDER>" + order
        + "</MEANINGCONCEPTDISPLAYORDER><VMPUBLICID>");
  }
}
