package org.metadatacenter.cadsr.ingestor.tools.cde.config;

import org.apache.commons.cli.*;
import org.metadatacenter.cadsr.ingestor.util.CedarServerUtil;
import org.metadatacenter.cadsr.ingestor.util.Constants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ConfigSettingsParser {

  private static final Logger logger = LoggerFactory.getLogger(ConfigSettingsParser.class);

  public static ConfigSettings parse(String[] args) {
    try {
      return parseOrRefuse(args);
    } catch (ParseException e) {
      logger.error("Error parsing command-line arguments: " + e.getMessage());
      logger.info("For CDE imports use cedar-cadsr-direct-import. This command only updates categories.");
      HelpFormatter formatter = new HelpFormatter();
      formatter.printHelp("mvn exec:java@cedar-cadsr-updater -Dexec.args=\"[options]\"\nOptions:", options());
      System.exit(1);
      return null;
    }
  }

  static ConfigSettings parseOrRefuse(String[] args) throws ParseException {
    CommandLine cmd = DefaultParser.builder().setAllowPartialMatching(false).get().parse(options(), args);
    if (!cmd.getArgList().isEmpty() || !(cmd.hasOption("t") || cmd.hasOption("d"))) {
      throw new ParseException("Choose --update-categories or --delete-categories");
    }
    ConfigSettings settings = new ConfigSettings();
    settings.setExecutionFolder(cmd.getOptionValue("x", Constants.EXECUTION_FOLDER));
    settings.setCadsrAdminApikey(cmd.getOptionValue("k"));
    try {
      settings.setCedarServer(CedarServerUtil.toCedarServerFromServerName(cmd.getOptionValue("s")));
    } catch (IllegalArgumentException e) {
      throw new ParseException(e.getMessage());
    }
    settings.setDeleteCategories(cmd.hasOption("d"));
    settings.setUpdateCategories(cmd.hasOption("t"));
    if (settings.getUpdateCategories() && !cmd.hasOption("g") && !cmd.hasOption("G")) {
      throw new ParseException("Choose --categories-file or --ftp-categories-folder");
    }
    settings.setCategoriesFilePath(cmd.getOptionValue("G"));
    if (cmd.hasOption("g")) {
      if (!cmd.hasOption("h") || !cmd.hasOption("u") || !cmd.hasOption("p")) {
        throw new ParseException("FTP download requires host (-h), user name (-u) and password (-p)");
      }
      settings.setFtpCategoriesFolder(cmd.getOptionValue("g"));
      settings.setFtpHost(cmd.getOptionValue("h"));
      settings.setFtpUser(cmd.getOptionValue("u"));
      settings.setFtpPassword(cmd.getOptionValue("p"));
    }
    return settings;
  }

  private static Options options() {
    Options options = new Options();
    options.addRequiredOption("k", "apikey", true, "[REQUIRED] API key of CEDAR's caDSR Admin user");
    options.addRequiredOption("s", "server", true, "[REQUIRED] Target CEDAR server. Possible values: local, staging, production");
    options.addOption("x", "cadsr-exec-folder", true, "Parent directory for temporary category files");
    options.addOption("t", "update-categories", false, "Update CEDAR categories");
    options.addOption("d", "delete-categories", false, "Delete existing CEDAR caDSR categories (excluding its root)");

    options.addOption("h", "ftp-host", true, "caDSR FTP host, optionally followed by :port");
    options.addOption("u", "ftp-user", true, "caDSR FTP user name");
    options.addOption("p", "ftp-password", true, "caDSR FTP password");

    // Either a categories XML file or FTP configuration settings are required
    OptionGroup categoriesGroup = new OptionGroup();
    categoriesGroup.addOption(new Option("g", "ftp-categories-folder", true, "caDSR FTP categories working directory"));
    categoriesGroup.addOption(new Option("G", "categories-file", true, "caDSR XML Categories .zip file path"));
    categoriesGroup.setRequired(false); // Only required when updating categories
    options.addOptionGroup(categoriesGroup);

    // Accepted for scripts that already ran category-only updates with the formerly required folder.
    options.addOption("f", "folder", true, "Deprecated. Category updates ignore this option.");
    return options;
  }
}
