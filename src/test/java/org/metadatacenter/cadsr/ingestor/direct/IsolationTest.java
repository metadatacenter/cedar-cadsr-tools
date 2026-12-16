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

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps the direct importer free of the OWL and BioPortal path, and keeps the legacy tools independent of it. The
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
      "org.semanticweb", "owlapi", "ValueSetsOntologyManager", "ValueSetUtil", "CedarServices", "bioportal",
      "BioPortal", "ontology/load");

  private static List<Path> javaFiles(Path root) throws IOException {
    assertTrue(Files.isDirectory(root), "Run from the module directory; missing " + root.toAbsolutePath());
    try (Stream<Path> walk = Files.walk(root)) {
      return walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
    }
  }

  @Test
  void theDirectPathUsesNoOntologyOrBioPortalCode() throws IOException {
    List<String> problems = new ArrayList<>();
    Pattern legacyImport = Pattern.compile("^import (static )?(org\\.metadatacenter\\.cadsr\\.ingestor\\.[\\w.]+);",
        Pattern.MULTILINE);
    for (Path file : javaFiles(DIRECT)) {
      // Comments may explain what the path avoids; only code counts.
      String text = Files.readString(file).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)^\\s*//.*$", "");
      boolean guard = file.getFileName().toString().equals("OutboundGuard.java");
      for (String token : FORBIDDEN) {
        if (!guard && text.contains(token)) {
          problems.add(file + " mentions " + token);
        }
      }
      Matcher m = legacyImport.matcher(text);
      while (m.find()) {
        String imported = m.group(2);
        if (!imported.startsWith("org.metadatacenter.cadsr.ingestor.direct.") && !ALLOWED_LEGACY.contains(imported)) {
          problems.add(file + " imports legacy class " + imported);
        }
      }
      if (text.toLowerCase(Locale.ROOT).contains("\".owl\"") && !guard) {
        problems.add(file + " names an OWL file");
      }
    }
    assertTrue(problems.isEmpty(), String.join("\n", problems));
  }

  @Test
  void theAllowedLegacyClassesStayFreeOfOntologyCode() throws IOException {
    List<String> problems = new ArrayList<>();
    for (String className : ALLOWED_LEGACY) {
      Path file = Path.of("src/main/java", className.replace('.', '/') + ".java");
      String text = Files.readString(file);
      for (String token : List.of("org.semanticweb", "owlapi", "ValueSetsOntologyManager", "CedarServices")) {
        if (text.contains(token)) {
          problems.add(file + " now mentions " + token + "; the direct path must stop using it");
        }
      }
    }
    assertTrue(problems.isEmpty(), String.join("\n", problems));
  }

  @Test
  void theLegacyToolsDoNotDependOnTheDirectPath() throws IOException {
    List<String> problems = new ArrayList<>();
    for (Path file : javaFiles(MAIN)) {
      if (file.startsWith(DIRECT)) {
        continue;
      }
      if (Files.readString(file).contains("org.metadatacenter.cadsr.ingestor.direct")) {
        problems.add(file.toString());
      }
    }
    assertTrue(problems.isEmpty(), "Legacy sources that use the direct path: " + problems);
  }
}
