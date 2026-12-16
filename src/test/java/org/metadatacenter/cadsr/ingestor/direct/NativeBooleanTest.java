package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.mapping.Canonical;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;
import org.metadatacenter.cadsr.ingestor.direct.plan.Planner;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NativeBooleanTest {
  private static final ImportOptions NATIVE = ImportOptions.defaults().withNativeBoolean(true)
      .withDuration(true).withTemporalRules(true).withSeparateCodeMeanings(true);

  private static String example(String id) throws IOException {
    return Files.readString(Path.of("src/test/resources/cde-sample-" + id + ".xml"));
  }

  private static ImportPlan plan(String xml, ImportOptions options) {
    return new Planner(options).plan(CadsrXmlReader.readXml("source.xml", xml), Inventory.offline(), Ledger.inMemory());
  }

  @Test void oneDefinitionTwoIndependentQuestions() throws Exception {
    String first = example("2611972");
    String second = first.replace("2611972", "7700002").replace("Single Nucleotide Polymorphism", "Another question")
        .replace("<REFERENCEDOCUMENTSLIST/>", """
            <REFERENCEDOCUMENTSLIST><REFERENCEDOCUMENTSLIST_ITEM>
              <DocumentType>Preferred Question Text</DocumentType>
              <DocumentText>Has the status changed?</DocumentText>
            </REFERENCEDOCUMENTSLIST_ITEM></REFERENCEDOCUMENTSLIST>""");
    String xml = Synthetic.export(first, second);
    var baseline = plan(xml, NATIVE.withNativeBoolean(false));
    assertEquals("boolean-binding-unsupported", baseline.domains.get(0).reasonCode);
    assertFalse(baseline.options.toJson().has("nativeBoolean"));
    var result = plan(xml, NATIVE);
    assertEquals(result.toJson(), plan(xml, NATIVE).toJson());
    String json = result.toJson().toString();
    assertEquals(json, Canonical.parse(json).toString());
    assertEquals(1, result.domains.size());
    var domain = result.domains.get(0);
    assertTrue(domain.usable(), domain.reasonDetail);
    assertEquals(new DomainKey("2178538", "1"), domain.key);
    assertEquals(Canonical.parse("{\"datatype\":\"xsd:boolean\"}"), domain.mapping.mappedRules());
    assertEquals("java.lang.Boolean", domain.mapping.source().required("datatype").textValue());
    assertEquals(List.of("2611972v1", "7700002v1"), domain.usedBy);
    assertEquals(2, result.fields.size());
    assertEquals("Has the status changed?", result.fields.get(1).preferredQuestion);
    assertNotEquals(result.fields.get(0).name, result.fields.get(1).name);
    for (var field : result.fields) {
      assertEquals(domain.key, field.domainKey);
      assertEquals("boolean-field", field.fieldType);
      assertEquals(ImportPlan.FieldAction.CREATE_BOUND, field.action);
    }
    assertThrows(IllegalArgumentException.class, () -> ApplierTest.plan(ApplierTest.cedar(), Ledger.inMemory(),
        xml, NATIVE));
  }

  @Test void codedExampleKeepsTheEntireCrosswalk() throws IOException {
    String xml = example("2968037");
    var result = plan(xml, NATIVE);
    assertEquals("controlled-term-field", result.field("2968037", "1").fieldType);
    var domains = Canonical.parse(result.crosswalk().toString()).required("domains");
    assertEquals(plan(xml, ImportOptions.defaults()).crosswalk().required("domains"), domains);
    var entries = domains.required("2321242v1.1").required("entries");
    assertEquals(2, entries.size());
    for (var entry : entries) {
      String code = entry.required("code").textValue();
      assertTrue(List.of("0", "1").contains(code));
      assertEquals(code.equals("1") ? "C68850" : "C68851", entry.required("conceptsRaw").textValue());
      assertEquals(code.equals("1") ? "2574502" : "2574501", entry.required("valueMeaningId").textValue());
      assertEquals("1", entry.required("valueMeaningVersion").textValue());
      assertEquals("NCI Thesaurus", entry.required("conceptOrigin").textValue());
    }
  }

  @Test void thirdStatesAndCodesAreNeverBoolean() {
    for (String answer : List.of("Unknown", "Not assessed", "Not applicable", "Refused")) {
      var domain = Synthetic.enumerated("900001", "1").datatype("BOOLEAN")
          .pv("0", "No", "100").pv("1", "Yes", "101").pv("9", answer, "109");
      var result = plan(Synthetic.cde("900002", "1").domain(domain).xml(), NATIVE);
      assertEquals("controlled-term-field", result.fields.get(0).fieldType);
      var entries = result.domains.get(0).mapping.entries();
      assertEquals(3, entries.size());
      assertTrue(entries.stream().anyMatch(e -> e.member() && e.code().equals("9") && e.label().equals(answer)));
    }
  }

  private static void held(String xml) {
    var result = plan(xml, NATIVE);
    assertEquals(0, result.pendingWrites());
    assertEquals("boolean-review-required", result.domains.get(0).reasonCode);
    assertEquals(ImportPlan.FieldAction.UNCONVERTED, result.fields.get(0).action);
  }

  @Test void aliasesAndUnreviewedRevisionsRequireEvidence() throws IOException {
    String xml = example("2611972");
    for (String type : List.of("BOOLEAN", "xsd:boolean", "ISO21090BLv1.0", "ISO21090BLNTNULv1.0",
        "BoOl", "xsd:boolean' THEN 'xsd:boolean'")) {
      held(xml.replace("<Datatype>java.lang.Boolean", "<Datatype>" + type));
    }
    held(xml.replace("2178538", "2716529"));
    held(xml.replace("<Version>1", "<Version>2"));
    held(xml.replace("true or false", "true or false or missing"));
  }

  @Test void inspectRestrictionsBeforeDroppingXml() throws IOException {
    String xml = example("2611972");
    for (String tag : List.of("UnitOfMeasure", "MinimumLength", "MaximumLength", "DecimalPlace",
        "CharacterSetName", "MinimumValue", "MaximumValue", "DisplayFormat", "Rule")) {
      held(xml.replace("<" + tag + " NULL=\"TRUE\"/>", "<" + tag + ">0</" + tag + ">"));
    }
    for (String extra : List.of("DefaultValue", "NullFlavor", "MissingValue", "Dependency", "Pattern", "ValueMeaning")) {
      held(xml.replace("</VALUEDOMAIN>", "<" + extra + ">false</" + extra + "></VALUEDOMAIN>"));
    }
    held(xml.replace("<Datatype>", "<Datatype nullFlavor=\"UNK\">"));
    held(xml.replace("<PermissibleValues/>", "<PermissibleValues><PermissibleValues_ITEM>"
        + "<VALIDVALUE>0</VALIDVALUE></PermissibleValues_ITEM></PermissibleValues>"));
    String restricted = xml.replace("</DataElement>", "<Default>false</Default></DataElement>");
    held(restricted);
    held(xml.replace("<Representation>", "<Representation><Dependency>1</Dependency>"));
    held(xml.replace("<PermissibleValues/>", "<PermissibleValues><PermissibleValues_ITEM/></PermissibleValues>"));
    held(xml.replace("Obsolete", "Unknown"));
    String stale = xml.replace("<WorkflowStatus>RELEASED", "<WorkflowStatus>RETIRED");
    assertEquals(0, plan(Synthetic.export(xml, stale), NATIVE).pendingWrites());
    assertEquals(0, plan(Synthetic.export(xml, restricted), NATIVE).pendingWrites());
  }
}
