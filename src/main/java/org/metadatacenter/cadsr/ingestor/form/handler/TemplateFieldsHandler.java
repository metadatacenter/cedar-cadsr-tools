package org.metadatacenter.cadsr.ingestor.form.handler;

import org.metadatacenter.cadsr.form.schema.Form;
import org.metadatacenter.cadsr.form.schema.Module;
import org.metadatacenter.cadsr.form.schema.Question;
import org.metadatacenter.cadsr.form.schema.ValidValue;
import org.metadatacenter.cadsr.ingestor.direct.mapping.CodeIris;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.form.FormParseReporter;
import org.metadatacenter.cadsr.ingestor.form.FormUtil;
import org.metadatacenter.cadsr.ingestor.util.CedarFieldUtil;
import org.metadatacenter.cadsr.ingestor.util.CedarServices;
import org.metadatacenter.cadsr.ingestor.util.Constants.CedarServer;
import org.metadatacenter.cadsr.ingestor.util.GeneralUtil;
import org.metadatacenter.model.ModelNodeNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.*;

import static org.metadatacenter.model.ModelNodeNames.*;

public class TemplateFieldsHandler implements ModelHandler {

  private static final Logger logger = LoggerFactory.getLogger(TemplateFieldsHandler.class);
  private CedarServer cedarServer;
  private String apiKey;
  private List<Map<String, Object>> fields = new ArrayList<>();
  private String reportId;

  public TemplateFieldsHandler(CedarServer cedarServer, String apiKey, String reportId) {
    this.cedarServer = cedarServer;
    this.apiKey = apiKey;
    this.reportId = reportId;
  }

  public TemplateFieldsHandler handle(Form form) throws IOException {
    List<Module> modules = form.getModule();
    sortModules(modules);
    for (Module module : modules) {
      handleModule(module);
    }
    return this;
  }

  private void handleModule(Module module) throws IOException {
    handleModuleInfo(module);
    List<Question> questions = module.getQuestion();
    sortQuestions(questions);
    for (Question question : questions) {
      handleQuestion(question);
    }
  }

  private void handleModuleInfo(Module module) {
    if (!GeneralUtil.isNullOrEmpty(module.getLongName())) {
      FormParseReporter.getInstance().addMessage(reportId, "Added section: " + module.getLongName());
      Map<String, Object> sectionBreak = CedarFieldUtil.generateDefaultSectionBreak(module.getLongName(), "",
          cedarServer);
      fields.add(sectionBreak);
    }
  }

  private void handleQuestion(Question question) throws IOException {
    if (question.getDataElement() != null) {
      Optional<Map<String, Object>> result =
          CedarServices.searchCdeByPublicIdAndVersion(question.getDataElement().getPublicID(),
              question.getDataElement().getVersion(), cedarServer, apiKey);
      if (result.isPresent()) {
        Map<String, Object> cde = result.get();
        cde = customizeCde(cde, question);
        fields.add(cde);
        FormParseReporter.getInstance().addMessage(reportId, "Added CDE-based field. (PublicId: "
            + question.getDataElement().getPublicID() + "; Version: " + question.getDataElement().getVersion() + ")");
      } else {
        FormParseReporter.getInstance().addMessage(reportId, "CDE-based field not found in CEDAR. Ignored. (PublicId: "
            + question.getDataElement().getPublicID() + "; Version: " + question.getDataElement().getVersion() + ")");
        logger.warn("CDE not found: PublicId: " + question.getDataElement().getPublicID() + " ; Version: " + question.getDataElement().getVersion());
      }
    } else {
      FormParseReporter.getInstance().addMessage(reportId, "Field does not have an associated CDE. Ignored. (PublicId: "
          + question.getPublicID() + ")");
      logger.info("The question does not have an associated data element. Question publicId: " + question.getPublicID());
    }
  }

  private Map<String, Object> customizeCde(Map<String, Object> cde, Question question) {
    String label = question.getQuestionText();
    if (!GeneralUtil.isNullOrEmpty(label)) {
      cde.put(SKOS_PREFLABEL, label);
    }
    if (!question.getValidValue().isEmpty()) {
      matchFormAnswers(cde, question);
    }
    return cde;
  }

  // A form may list fewer answers than its CDE. Only an explicit, locally materialized list
  // can be compared without a terminology lookup. Never weaken a published binding.
  static void matchFormAnswers(Map<String, Object> field, Question question) {
    var element = question.getDataElement();
    var domain = element.getValueDomain();
    String problem = "Cannot match form answers for CDE " + element.getPublicID();
    if (domain == null || domain.getPublicID() == null
        || !(field.get("_valueConstraints") instanceof Map<?, ?> rules)
        || !(rules.get("classes") instanceof List<?> classes) || classes.isEmpty()) {
      throw new IllegalArgumentException(problem + ". Import the CDE with an explicit code list first.");
    }
    for (String other : List.of("valueSets", "ontologies", "branches", "actions", "literals", "exclusions")) {
      if (rules.containsKey(other) && !List.of().equals(rules.get(other))) {
        throw new IllegalArgumentException(problem + ". Additional answer rules need review.");
      }
    }
    Map<String, Map<?, ?>> byCode = new HashMap<>();
    for (Object item : classes) {
      if (!(item instanceof Map<?, ?> term) || !(term.get("uri") instanceof String uri)) {
        throw new IllegalArgumentException(problem + ". Missing answer identifier.");
      }
      String code = CodeIris.code(ImportOptions.DEFAULT_CODE_NAMESPACE, domain.getPublicID(), uri);
      if (code == null || code.isEmpty()
          || !uri.equals(CodeIris.iri(ImportOptions.DEFAULT_CODE_NAMESPACE, domain.getPublicID(), code))
          || byCode.put(code, term) != null) {
        throw new IllegalArgumentException(problem + ". Unknown or ambiguous answer identifier.");
      }
    }
    List<ValidValue> ordered = new ArrayList<>(question.getValidValue());
    ordered.sort(Comparator.comparing(ValidValue::getDisplayOrder,
        Comparator.nullsLast(Comparator.comparingInt(Integer::parseInt))));
    List<Map<?, ?>> selected = new ArrayList<>();
    for (ValidValue value : ordered) {
      Map<?, ?> term = byCode.remove(value.getValue());
      if (term == null) {
        throw new IllegalArgumentException(problem + ". Missing or repeated form code.");
      }
      selected.add(term);
    }
    if (field.containsKey("_valueConstraintRef")) {
      if (!byCode.isEmpty()) {
        throw new IllegalArgumentException(problem + ". The form narrows a shared constraint.");
      }
      return;
    }
    if (!byCode.isEmpty() && rules.get("defaultValue") != null) {
      if (!(rules.get("defaultValue") instanceof Map<?, ?> preset) || !(preset.get("termUri") instanceof String uri)
          || selected.stream().noneMatch(term -> uri.equals(term.get("uri")))) {
        throw new IllegalArgumentException(problem + ". The form cannot retain the CDE default.");
      }
    }
    Map<String, Object> inline = new LinkedHashMap<>();
    rules.forEach((key, value) -> inline.put((String) key, value));
    inline.put("classes", selected);
    field.put("_valueConstraints", inline);
  }

  private Map<String, Object> getUpdatedUi(String fieldName, String fieldDescription, Map<String, Object> templateMap) {
    Map<String, Object> ui = (Map<String, Object>) templateMap.get(ModelNodeNames.UI);
    // Update order
    ((List<String>) ui.get(ModelNodeNames.UI_ORDER)).add(fieldName);
    // Update property labels
    ((Map<String, String>) ui.get(ModelNodeNames.UI_PROPERTY_LABELS)).put(fieldName, fieldName);
    // Update property descriptions
    ((Map<String, String>) ui.get(ModelNodeNames.UI_PROPERTY_DESCRIPTIONS)).put(fieldName, fieldDescription);
    return ui;
  }

  private Map<String, Object> getUpdatedPropertiesContextProperties(String fieldName, Map<String, Object> templateMap) {
    Map<String, Object> properties = (Map<String, Object>) templateMap.get(JSON_SCHEMA_PROPERTIES);
    Map<String, Object> propertiesContext = (Map<String, Object>) properties.get(JSON_LD_CONTEXT);
    Map<String, Object> propertiesContextProperties = (Map<String, Object>) propertiesContext.get(JSON_SCHEMA_PROPERTIES);
    propertiesContextProperties.put(fieldName, Map.of(JSON_SCHEMA_ENUM,
        List.of("https://schema.metadatacenter.org/properties/" + UUID.randomUUID())));
    return propertiesContextProperties;
  }

  private List<String> getUpdatedPropertiesContextRequired(String fieldName, Map<String, Object> templateMap) {
    Map<String, Object> properties = (Map<String, Object>) templateMap.get(JSON_SCHEMA_PROPERTIES);
    Map<String, Object> propertiesContext = (Map<String, Object>) properties.get(JSON_LD_CONTEXT);
    List<String> propertiesContextRequired = (List<String>) propertiesContext.get(JSON_SCHEMA_REQUIRED);
    if (!propertiesContextRequired.contains(fieldName)) {
      propertiesContextRequired.add(fieldName);
    }
    return propertiesContextRequired;
  }

  private List<String> getUpdatedRequired(String fieldName, Map<String, Object> templateMap) {
    List<String> required = new ArrayList<>((List<String>) templateMap.get(JSON_SCHEMA_REQUIRED));
    if (!required.contains(fieldName)) {
      required.add(fieldName);
    }
    return required;
  }

  /**
   * Sort modules based on their displayOrder. We consider that null is greater than non-null (nullsLast policy)
   */
  private void sortModules(List<Module> modules) {
    modules.sort((m1, m2) -> {
      if (m1.getDisplayOrder() == null && m2.getDisplayOrder() == null) {
        return 0;
      } else if (m1.getDisplayOrder() == null) {
        return 1;
      } else if (m2.getDisplayOrder() == null) {
        return -1;
      }
      return Integer.compare(Integer.parseInt(m1.getDisplayOrder()), Integer.parseInt(m2.getDisplayOrder()));
    });
  }

  /**
   * Sort questions based on their displayOrder. We consider that null is greater than non-null (nullsLast policy)
   */
  private void sortQuestions(List<Question> questions) {
    questions.sort((q1, q2) -> {
      if (q1.getDisplayOrder() == null && q2.getDisplayOrder() == null) {
        return 0;
      } else if (q1.getDisplayOrder() == null) {
        return 1;
      } else if (q2.getDisplayOrder() == null) {
        return -1;
      }
      return Integer.compare(Integer.parseInt(q1.getDisplayOrder()), Integer.parseInt(q2.getDisplayOrder()));
    });
  }

  @Override
  public void apply(Map<String, Object> templateMap) { // Add all fields to the template
    for (Map<String, Object> field : fields) {
      if (field.containsKey("_valueConstraintRef")) {
        templateMap.put(ModelNodeNames.SCHEMA_ORG_SCHEMA_VERSION, "1.7.0");
      }
      String fieldName = FormUtil.preprocessFieldName((String) field.get(ModelNodeNames.SCHEMA_ORG_NAME));
      String fieldDescription = (String) field.get(ModelNodeNames.SCHEMA_ORG_DESCRIPTION);
      String fieldInputType = ((Map<String, String>) field.get(UI)).get(UI_FIELD_INPUT_TYPE);
      // Update _ui
      templateMap.replace(ModelNodeNames.UI, getUpdatedUi(fieldName, fieldDescription, templateMap));
      // Update properties
      ((Map<String, Object>) templateMap.get(JSON_SCHEMA_PROPERTIES)).put(fieldName, field);

      if (!fieldInputType.equals(FIELD_INPUT_TYPE_SECTION_BREAK)) { // If the field is not a section break
        // Update properties.@context.properties
        ((Map<String, Object>) ((Map<String, Object>) templateMap.get(JSON_SCHEMA_PROPERTIES)).get(JSON_LD_CONTEXT)).
            replace(JSON_SCHEMA_PROPERTIES, getUpdatedPropertiesContextProperties(fieldName, templateMap));
        // Update properties.@context.required
        ((Map<String, Object>) ((Map<String, Object>) templateMap.get(JSON_SCHEMA_PROPERTIES)).get(JSON_LD_CONTEXT)).
            replace(JSON_SCHEMA_REQUIRED, getUpdatedPropertiesContextRequired(fieldName, templateMap));
        // Update required
        templateMap.replace(JSON_SCHEMA_REQUIRED, getUpdatedRequired(fieldName, templateMap));
      }
    }
  }

}
