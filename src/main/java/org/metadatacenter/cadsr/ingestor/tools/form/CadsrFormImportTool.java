package org.metadatacenter.cadsr.ingestor.tools.form;

import org.metadatacenter.cadsr.form.schema.Form;
import org.metadatacenter.cadsr.ingestor.form.FormUtil;
import org.metadatacenter.cadsr.ingestor.form.FormParseResult;
import org.metadatacenter.cadsr.ingestor.tools.form.config.ConfigSettings;
import org.metadatacenter.cadsr.ingestor.tools.form.config.ConfigSettingsParser;
import org.metadatacenter.cadsr.ingestor.util.GeneralUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.xml.bind.JAXBException;
import java.io.FileInputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class CadsrFormImportTool {

  private static final Logger logger = LoggerFactory.getLogger(CadsrFormImportTool.class);

  public static void main(String[] args) throws IOException, JAXBException {
    run(args, FormUtil::getTemplateMapFromForm);
  }

  @FunctionalInterface
  interface Translator {
    FormParseResult translate(Form form, String reportId) throws IOException;
  }

  static void run(String[] args, Translator translator) throws IOException, JAXBException {

    long startNanos = System.nanoTime();
    final LocalDateTime startTime = LocalDateTime.now();
    ConfigSettings settings = ConfigSettingsParser.parse(args);

    try (var input = new FileInputStream(settings.getFormFilePath())) {
      logger.info("#####################################################################");
      logger.info("#              CEDAR - caDSR Form Ingestion Tool                    #");
      logger.info("#####################################################################");
      logger.info("# Execution started at " + startTime);
      logger.info("# Execution settings:");
      logger.info("#   - Input form: " + settings.getFormFilePath());
      logger.info("#####################################################################\n");

      logger.info("Reading input form: " + settings.getFormFilePath());

      Form form = FormUtil.getForm(input);

      Map<String, Object> templateMap = translator.translate(form, "sampleId").getTemplateMap();

      System.out.println(GeneralUtil.convertMapToJson(templateMap));

      printSummary(startNanos, startTime);

    }
  }

  private static void printSummary(long startNanos, LocalDateTime startTime) {
    long elapsedTimeInSeconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startNanos);
    long hours = elapsedTimeInSeconds / 3600;
    long minutes = (elapsedTimeInSeconds % 3600) / 60;
    long seconds = (elapsedTimeInSeconds % 60);
    logger.info("#####################################################################");
    logger.info("#                        EXECUTION SUMMARY                          #");
    logger.info("#####################################################################");
    logger.info("#  - Total time: " + String.format("%02d:%02d:%02d", hours, minutes, seconds));
    logger.info("#  - Started at: " + startTime);
    logger.info("#  - Finished at: " + LocalDateTime.now());
    logger.info("#####################################################################");
  }

}
