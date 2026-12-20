package org.metadatacenter.cadsr.ingestor.form;

import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Unmarshaller;
import org.metadatacenter.cadsr.form.schema.Form;
import org.metadatacenter.cadsr.ingestor.util.CedarServerUtil;
import org.metadatacenter.cadsr.ingestor.util.Constants;
import org.metadatacenter.cadsr.ingestor.util.GeneralUtil;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Map;

public class FormUtil {

  public static Form getForm(InputStream is) throws JAXBException, IOException {
    JAXBContext jaxbContext = JAXBContext.newInstance(Form.class);
    Unmarshaller jaxbUnmarshaller = jaxbContext.createUnmarshaller();
    InputStream cleanIs = GeneralUtil.processInvalidXMLCharacters(is);
    return (Form) jaxbUnmarshaller.unmarshal(new InputStreamReader(cleanIs, Constants.CHARSET));
  }

  public static FormParseResult getTemplateMapFromForm(Form form, String reportId) throws IOException {
    String host = System.getenv("CEDAR_HOST");
    String apiKey = System.getenv("CEDAR_CADSR_ADMIN_USER_API_KEY");
    if (host == null || host.isBlank() || apiKey == null || apiKey.isBlank()) {
      throw new IllegalArgumentException("Form translation needs CEDAR_HOST and CEDAR_CADSR_ADMIN_USER_API_KEY");
    }
    return getTemplateMapFromForm(form, reportId, CedarServerUtil.toCedarServerFromHostName(host), apiKey);
  }

  public static FormParseResult getTemplateMapFromForm(Form form, String reportId, Constants.CedarServer server,
                                                       String apiKey) throws IOException {
    Map<String, Object> templateMap = new HashMap<>();
    try {
      FormParser.parseForm(form, templateMap, reportId, server, apiKey);
      return new FormParseResult(templateMap, FormParseReporter.getInstance().getMessages(reportId));
    } finally {
      FormParseReporter.getInstance().remove(reportId);
    }
  }

  /**
   * Preprocess the field name to ensure it's valid according to the CEDAR validator
   */
  public static String preprocessFieldName(String fieldName) {
    fieldName = fieldName.replace(".", "_");
    return fieldName;
  }

}
