package org.metadatacenter.cadsr.ingestor.form;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.form.schema.Form;
import org.metadatacenter.cadsr.form.schema.Module;
import org.metadatacenter.cadsr.form.schema.Question;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.util.Constants;
import org.metadatacenter.cadsr.ingestor.util.StubCedar;
import org.metadatacenter.cadsr.ingestor.util.StubCedar.Reply;

import java.io.InputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Tag("integration")
class FormParserTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String INITIALS = "https://repo.metadatacenter.orgx/template-fields/11111111-1111-2222-3333-444455556666";
  private static final String GENDER = "https://repo.metadatacenter.orgx/template-fields/22222222-1111-2222-3333-444455556666";
  private static final String GENDER_VALUES = ImportOptions.DEFAULT_CODE_NAMESPACE + "2015156/codes/";

  private Form form;
  private String genderRules = """
      "_valueConstraints": {"classes": [%s]}""".formatted(
          String.join(",", value("UNKNOWN"), value("FEMALE"), value("NOT%20REPORTED"), value("MALE")));
  private StubCedar cedar;

  @BeforeEach
  void startCedar() throws Exception {
    try (InputStream in = getClass().getResourceAsStream("/xml/examples/forms/form2.xml")) {
      form = FormUtil.getForm(in);
    }
    cedar = StubCedar.start();
    cedar.answer("GET", "/resource/search", request -> {
      if (request.query().startsWith("q=2001039&")) {
        return new Reply(200, found(INITIALS, "2001039", "4.0.0"));
      }
      if (request.query().startsWith("q=62&")) {
        return new Reply(200, found(GENDER, "62", "6.0.0"));
      }
      return new Reply(200, "{\"totalCount\": 0, \"resources\": []}");
    });
    cedar.answer("GET", "/resource/template-fields/11111111", 200, """
        {"@id": "%s", "schema:name": "Person Initials (2001039)", "schema:description": "Initials",
         "skos:prefLabel": "Initials", "_ui": {"inputType": "textfield"}}""".formatted(INITIALS));
    cedar.answer("GET", "/resource/template-fields/22222222", request -> new Reply(200, """
        {"@id": "%s", "schema:name": "Person Gender v6.0 (62)", "schema:description": "Gender",
         "skos:prefLabel": "Gender", "_ui": {"inputType": "textfield"}, %s}""".formatted(GENDER, genderRules)));
    cedar.answer("GET", "/resource/template-fields/11111111-1111-2222-3333-444455556666/report", 200,
        "{\"parentPath\": \"/Shared/CDE\"}");
    cedar.answer("GET", "/resource/template-fields/22222222-1111-2222-3333-444455556666/report", 200,
        "{\"parentPath\": \"/Shared/CDE\"}");
  }

  @AfterEach
  void stopCedar() {
    cedar.close();
  }

  private FormParseResult translate() throws Exception {
    return FormUtil.getTemplateMapFromForm(form, "form-parser-test", Constants.CedarServer.LOCAL, "key");
  }

  @Test
  void sharedAnswersKeepTheirExactRevisionAndOrder() throws Exception {
    genderRules = """
        "_valueConstraintRef": {"id":"https://repo.metadatacenter.orgx/value-constraints/abc","version":"1.2.3"},
        "_valueConstraints": {"classes": [%s]}""".formatted(
            String.join(",", value("UNKNOWN"), value("FEMALE"), value("MALE")));
    JsonNode template = JSON.valueToTree(translate().getTemplateMap());
    JsonNode gender = template.path("properties").path("Person Gender v6_0 (62)");
    assertEquals("1.7.0", template.path("schema:schemaVersion").asText());
    assertEquals("1.2.3", gender.path("_valueConstraintRef").path("version").asText());
    assertEquals(GENDER_VALUES + "UNKNOWN", gender.at("/_valueConstraints/classes/0/uri").asText());
  }

  @Test
  void refusesToNarrowASharedListOrDropAnInlineDefault() {
    String original = genderRules;
    genderRules = """
        "_valueConstraintRef": {"id":"https://repo.metadatacenter.orgx/value-constraints/abc","version":"1.2.3"},
        """ + original;
    assertThrows(IllegalArgumentException.class, this::translate);
    genderRules = original.replace("\"classes\"", """
        "defaultValue": {"termUri": "%sNOT%%20REPORTED"}, "classes" """.formatted(GENDER_VALUES));
    assertThrows(IllegalArgumentException.class, this::translate);
  }

  @Test
  void rejectsExternalOrUnmatchedListsWithoutLookingUpAnswers() {
    String original = genderRules;
    for (String rules : List.of("""
        "_valueConstraints": {"valueSets": [{"uri":"https://example.org/external"}]}""",
        original.replace("2015156/codes/", "999/codes/"), original.replace("FEMALE", "MALE"),
        original.replace("FEMALE", "female"), original.replace("NOT%20REPORTED", "NOT REPORTED"),
        original.replace("\"classes\"", "\"branches\":[{}], \"classes\""))) {
      genderRules = rules;
      assertThrows(IllegalArgumentException.class, this::translate, rules);
    }
    assertTrue(cedar.requests().stream().allMatch(request -> request.method().equals("GET")));
  }

  @Test
  void aFormBecomesATemplateOfTheCdesCedarHolds() throws Exception {
    FormParseResult result = translate();
    JsonNode template = JSON.valueToTree(result.getTemplateMap());

    assertEquals("2725838", template.get("schema:identifier").asText());
    assertEquals("Demo Enrollment (2725838)", template.get("schema:name").asText());
    assertEquals("1.0.0", template.get("pav:version").asText());
    assertEquals("bibo:published", template.get("bibo:status").asText(), "a released form becomes a published template");

    String initials = "Person Initials (2001039)";
    String gender = "Person Gender v6_0 (62)";
    assertEquals(List.of("DEMOGRAPHY", initials, gender, "HISTORY"), strings(template.get("_ui").get("order")),
        "modules and questions keep the form's order; a name loses the dots CEDAR refuses");
    List<String> required = strings(template.get("required"));
    assertTrue(required.containsAll(List.of(initials, gender)), "required: " + required);
    assertFalse(required.contains("DEMOGRAPHY"), "a section break holds no value");
    assertTrue(template.get("properties").get("@context").get("properties").has(gender));
    assertEquals("section-break", template.get("properties").get("HISTORY").get("_ui").get("inputType").asText());

    assertEquals(questionText(form, "2001039"), template.get("properties").get(initials).get("skos:prefLabel").asText(),
        "the question's wording becomes the field's label");

    JsonNode constraints = template.get("properties").get(gender).get("_valueConstraints");
    assertFalse(constraints.has("actions"));
    assertEquals(List.of(GENDER_VALUES + "FEMALE", GENDER_VALUES + "MALE", GENDER_VALUES + "UNKNOWN"),
        constraints.get("classes").findValuesAsText("uri"));
    assertTrue(cedar.requests().stream().allMatch(request -> request.method().equals("GET")));

    assertTrue(result.getReportMessages().containsAll(List.of(
        "Added section: DEMOGRAPHY",
        "Added CDE-based field. (PublicId: 62; Version: 6.0)",
        "CDE-based field not found in CEDAR. Ignored. (PublicId: 2171; Version: 4.0)",
        "Form translation complete")), "report: " + result.getReportMessages());
    for (StubCedar.Request request : cedar.requests()) {
      assertTrue(request.authorization().startsWith("apiKey ") && request.authorization().length() > 7, request.path());
    }
  }

  private static String found(String id, String publicId, String version) {
    return "{\"totalCount\": 1, \"resources\": [{\"@id\": \"" + id + "\", \"schema:identifier\": \"" + publicId
        + "\", \"pav:version\": \"" + version + "\"}]}";
  }

  private static String value(String notation) {
    return "{\"uri\":\"" + GENDER_VALUES + notation + "\"}";
  }

  private static String questionText(Form form, String dataElementPublicId) {
    for (Module module : form.getModule()) {
      for (Question question : module.getQuestion()) {
        if (question.getDataElement() != null && dataElementPublicId.equals(question.getDataElement().getPublicID())) {
          return question.getQuestionText();
        }
      }
    }
    throw new AssertionError("no question for " + dataElementPublicId);
  }

  private static List<String> strings(JsonNode array) {
    return java.util.stream.StreamSupport.stream(array.spliterator(), false).map(JsonNode::asText).toList();
  }
}
