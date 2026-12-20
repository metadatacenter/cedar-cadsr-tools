package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks every importer entry point, including form conversion and category updates. The
 * check reads the source tree, so it runs from the module directory as Maven runs tests.
 */
class IsolationTest {

  private static final Path MAIN = Path.of("src/main/java/org/metadatacenter/cadsr/ingestor");
  private static final Path DIRECT = MAIN.resolve("direct");

  /** Legacy classes the direct path may use. None of them reaches OWL, BioPortal or the legacy CEDAR services. */
  private static final Set<String> ALLOWED_LEGACY = Set.of(
      "org.metadatacenter.cadsr.ingestor.cde.CadsrConstants",
      "org.metadatacenter.cadsr.ingestor.cde.CadsrStatus",
      "org.metadatacenter.cadsr.ingestor.util.CedarServerUtil",
      "org.metadatacenter.cadsr.ingestor.util.Constants");

  private static final List<String> FORBIDDEN = List.of(
      "org.semanticweb", "owlapi", "ValueSetsOntologyManager", "ValueSetUtil", "integrated-search", "bioportal",
      "BioPortal", "ontology/load", "load-valuesets-ontology", "data.bioontology.org");

  private static List<Path> javaFiles(Path root) throws IOException {
    assertTrue(Files.isDirectory(root), "Run from the module directory; missing " + root.toAbsolutePath());
    try (Stream<Path> walk = Files.walk(root)) {
      return walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
    }
  }

  @Test
  void theImporterUsesNoOntologyOrBioPortalCode() throws IOException {
    List<String> problems = new ArrayList<>();
    Pattern legacyImport = Pattern.compile("^import (static )?(org\\.metadatacenter\\.cadsr\\.ingestor\\.[\\w.]+);",
        Pattern.MULTILINE);
    for (Path file : javaFiles(MAIN)) {
      // Comments may explain what the path avoids; only code counts.
      String text = Files.readString(file).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)^\\s*//.*$", "");
      boolean guard = file.getFileName().toString().equals("OutboundGuard.java");
      for (String token : FORBIDDEN) {
        if (!guard && text.contains(token)) {
          problems.add(file + " mentions " + token);
        }
      }
      if (text.toLowerCase(Locale.ROOT).contains("\".owl\"") && !guard) {
        problems.add(file + " names an OWL file");
      }
      if (!file.startsWith(DIRECT)) {
        continue;
      }
      Matcher m = legacyImport.matcher(text);
      while (m.find()) {
        String imported = m.group(2);
        if (!imported.startsWith("org.metadatacenter.cadsr.ingestor.direct.") && !ALLOWED_LEGACY.contains(imported)) {
          problems.add(file + " imports legacy class " + imported);
        }
      }
    }
    assertTrue(problems.isEmpty(), String.join("\n", problems));
  }

  @Test
  void noOwlApiOnTheClasspath() {
    assertNull(getClass().getResource("/org/semanticweb/owlapi/apibinding/OWLManager.class"));
  }
}
