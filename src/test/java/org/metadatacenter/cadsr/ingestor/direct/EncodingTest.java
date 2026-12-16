package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.mapping.Canonical;
import org.metadatacenter.cadsr.ingestor.direct.mapping.CodeIris;
import org.metadatacenter.cadsr.ingestor.direct.mapping.YamlEmitter;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Answer identities, the YAML the importer sends, and the canonical rule digest. */
class EncodingTest {

  private static final String NS = "https://repo.example.org/cadsr/value-domains/";
  private static final JsonNodeFactory F = JsonNodeFactory.instance;

  @Test
  void answerIrisKeepEveryCodeDistinctAndReversible() {
    List<String> codes = List.of("01", "1", " 1", "1 ", "a/b", "a%2Fb", "é", "Ünknown", "?", "#", "C-1.2_x~");
    Set<String> iris = new HashSet<>();
    for (String code : codes) {
      String iri = CodeIris.iri(NS, "8500001", code);
      assertTrue(iris.add(iri), "Collision for " + code);
      assertEquals(code, CodeIris.code(NS, "8500001", iri));
      assertTrue(iri.startsWith(NS + "8500001/codes/"));
      assertTrue(iri.substring(NS.length()).chars().noneMatch(c -> c == ' ' || c == '#' || c == '?'), iri);
    }
    assertEquals(NS + "8500001/codes/C-1.2_x~", CodeIris.iri(NS, "8500001", "C-1.2_x~"));
    assertEquals(NS + "8500001/codes/a%2Fb", CodeIris.iri(NS, "8500001", "a/b"));
    assertEquals(NS + "8500001/codes/%201", CodeIris.iri(NS, "8500001", " 1"));
    assertEquals(NS + "8500001/codes/%C3%A9", CodeIris.iri(NS, "8500001", "é"));
  }

  @Test
  void answerIrisIgnoreTheDomainVersionAndTheNamespaceSlash() {
    assertEquals(CodeIris.iri(NS, "8500001", "01"), CodeIris.iri(NS.substring(0, NS.length() - 1), "8500001", "01"));
    assertNotEquals(CodeIris.iri(NS, "8500001", "01"), CodeIris.iri(NS, "8500002", "01"));
    assertNull(CodeIris.code(NS, "8500002", CodeIris.iri(NS, "8500001", "01")));
    assertThrows(IllegalArgumentException.class, () -> CodeIris.iri(NS, "8500001", ""));
  }

  @Test
  void yamlKeepsCodeLikeStringsAsStrings() {
    ObjectNode root = F.objectNode();
    root.put("type", "value-constraint");
    root.put("name", "Answer: \"yes\" # or no");
    root.put("description", "Line one\nLine two\ttabbed");
    root.put("datatype", "iri");
    var values = root.putArray("values");
    for (String label : List.of("01", "yes", "null", "true", "~", "- dash", "1e3", "")) {
      values.addObject().put("type", "class").put("sourceAcronym", "LOCAL")
          .put("termIri", CodeIris.iri(NS, "8500001", label.isEmpty() ? "x" : label))
          .put("termType", "value").put("termLabel", label);
    }
    root.put("minValue", 0);
    root.put("maxValue", 12.5);
    root.putObject("constraint").put("id", "https://repo.example.org/value-constraints/1").put("version", "1.0.0");
    String yaml = YamlEmitter.write(root);
    ObjectNode parsed = MiniYaml.parse(yaml);
    assertEquals(Canonical.text(root), Canonical.text(parsed), yaml);
    assertTrue(parsed.at("/values/0/termLabel").isTextual());
    assertTrue(parsed.at("/values/2/termLabel").isTextual());
    assertTrue(yaml.contains("termLabel: \"01\""), yaml);
  }

  @Test
  void yamlEscapesControlCharactersWithoutReinterpretingLabels() {
    String label = "x\u0096y\u0085z\u007f\u2028\u2029 β \\u0096";
    ObjectNode root = F.objectNode().put("termLabel", label);
    String yaml = YamlEmitter.write(root);
    assertEquals("termLabel: \"x\\u0096y\\u0085z\\u007F\\u2028\\u2029 β \\\\u0096\"\n", yaml);
    assertEquals(root, MiniYaml.parse(yaml));
  }

  @Test
  void yamlRefusesKeysItCannotWritePlainly() {
    ObjectNode root = F.objectNode().put("schema:name", "x");
    assertThrows(IllegalArgumentException.class, () -> YamlEmitter.write(root));
    assertThrows(IllegalArgumentException.class, () -> YamlEmitter.write(F.arrayNode()));
  }

  @Test
  void ruleDigestIgnoresKeyOrderEntryOrderMetadataAndNumberSpelling() {
    ObjectNode a = F.objectNode().put("datatype", "xsd:decimal").put("minValue", 0).put("maxValue", 10);
    ObjectNode b = F.objectNode().put("maxValue", 10.0).put("datatype", "xsd:decimal").put("minValue", 0.00);
    b.put("requiredValue", true).put("schema:name", "ignored");
    assertEquals(Canonical.ruleDigest(a), Canonical.ruleDigest(b));
    assertNotEquals(Canonical.ruleDigest(a), Canonical.ruleDigest(a.deepCopy().put("maxValue", 11)));

    ObjectNode coded1 = F.objectNode().put("datatype", "iri");
    coded1.putArray("values").add(entry("1", "One")).add(entry("2", "Two"));
    ObjectNode coded2 = F.objectNode().put("datatype", "iri");
    coded2.putArray("values").add(entry("2", "Two")).add(entry("1", "One"));
    assertEquals(Canonical.ruleDigest(coded1), Canonical.ruleDigest(coded2));
    ObjectNode relabeled = F.objectNode().put("datatype", "iri");
    relabeled.putArray("values").add(entry("1", "Uno")).add(entry("2", "Two"));
    assertNotEquals(Canonical.ruleDigest(coded1), Canonical.ruleDigest(relabeled));
  }

  private static ObjectNode entry(String code, String label) {
    return F.objectNode().put("type", "class").put("sourceAcronym", "LOCAL")
        .put("termIri", CodeIris.iri(NS, "8500001", code)).put("termType", "value").put("termLabel", label);
  }
}
