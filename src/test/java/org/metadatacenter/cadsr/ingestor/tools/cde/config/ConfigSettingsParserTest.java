package org.metadatacenter.cadsr.ingestor.tools.cde.config;

import org.apache.commons.cli.ParseException;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.util.Constants.CedarServer;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ConfigSettingsParserTest {
  private ConfigSettings parse(String options) throws ParseException {
    return ConfigSettingsParser.parseOrRefuse(options.split(" "));
  }

  @Test
  void categoriesOnlyFromLocalArchive() throws Exception {
    ConfigSettings settings = parse("--server local --apikey key --update-categories --categories-file categories.zip");
    assertEquals(CedarServer.LOCAL, settings.getCedarServer());
    assertEquals("key", settings.getCadsrAdminApikey());
    assertTrue(settings.getUpdateCategories());
    assertFalse(settings.getDeleteCategories());
    assertEquals("categories.zip", settings.getCategoriesFilePath());
    assertNull(settings.getFtpHost());
    assertTrue(parse("-s staging -k key -f ignored -d").getDeleteCategories());
  }

  @Test
  void requiresOneSourceAndCompleteCredentialsForDownloads() throws Exception {
    String update = "-s local -k key -t";
    for (String invalid : List.of("-s local -k key", "-k key -d", "-s local -d", "-s invalid -k key -d", update,
        update + " -g a -G b", update + " -g a -u user -p secret", update + " -g a -h host -p secret",
        update + " -g a -h host -u user", update + " -G file unexpected")) {
      assertThrows(ParseException.class, () -> parse(invalid), invalid);
    }
    ConfigSettings settings = parse(update + " -g categories -h host -u user -p secret");
    assertEquals("categories", settings.getFtpCategoriesFolder());
    assertEquals("host", settings.getFtpHost());
    assertEquals("user", settings.getFtpUser());
    assertEquals("secret", settings.getFtpPassword());
  }

  @Test
  void rejectsRetiredFlagsEvenWithAValidCategoryOperation() {
    for (String flag : List.of("-c", "-e cdes", "-E cdes.zip", "-o folder", "--update-cdes", "--ontology-folder dir")) {
      assertThrows(ParseException.class, () -> parse("-s local -k key -t -G categories.zip " + flag), flag);
      assertThrows(ParseException.class, () -> parse("-s local -k key -d " + flag), flag);
    }
  }
}
