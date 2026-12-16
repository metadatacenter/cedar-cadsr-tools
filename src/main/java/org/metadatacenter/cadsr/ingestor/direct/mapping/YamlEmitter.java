package org.metadatacenter.cadsr.ingestor.direct.mapping;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes a JSON tree as block-style YAML for the CEDAR minimal YAML create routes. Every string is double-quoted
 * with JSON escaping, which YAML reads identically, so a code such as {@code 01}, {@code yes} or {@code null} stays
 * a string. Keys are emitted as given and must be plain identifiers.
 */
public final class YamlEmitter {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  // JSON permits literal C1 controls. YAML readers reject them or interpret them as line breaks.
  private static final Pattern YAML_SPECIAL = Pattern.compile("[\\x7f-\\x9f\\u2028\\u2029\\ufffe\\uffff]");

  private YamlEmitter() {
  }

  public static String write(JsonNode root) {
    if (!root.isObject()) {
      throw new IllegalArgumentException("The YAML root must be a mapping");
    }
    StringBuilder out = new StringBuilder();
    writeObject(root, 0, out, false);
    return out.toString();
  }

  private static void writeObject(JsonNode node, int indent, StringBuilder out, boolean firstLineIndented) {
    Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
    boolean first = true;
    while (fields.hasNext()) {
      Map.Entry<String, JsonNode> field = fields.next();
      checkKey(field.getKey());
      if (!(first && firstLineIndented)) {
        out.append(" ".repeat(indent));
      }
      first = false;
      out.append(field.getKey()).append(':');
      writeValue(field.getValue(), indent, out);
    }
  }

  private static void writeValue(JsonNode value, int indent, StringBuilder out) {
    if (value.isObject()) {
      if (value.size() == 0) {
        out.append(" {}\n");
      } else {
        out.append('\n');
        writeObject(value, indent + 2, out, false);
      }
    } else if (value.isArray()) {
      if (value.size() == 0) {
        out.append(" []\n");
      } else {
        out.append('\n');
        for (JsonNode element : value) {
          out.append(" ".repeat(indent + 2)).append("- ");
          if (element.isObject() && element.size() > 0) {
            writeObject(element, indent + 4, out, true);
          } else if (element.isArray()) {
            throw new IllegalArgumentException("Nested sequences are not supported");
          } else {
            out.append(scalar(element)).append('\n');
          }
        }
      }
    } else {
      out.append(' ').append(scalar(value)).append('\n');
    }
  }

  private static String scalar(JsonNode value) {
    if (value.isNull()) {
      return "null";
    }
    if (value.isBoolean()) {
      return value.asText();
    }
    if (value.isNumber()) {
      return value.decimalValue().toPlainString();
    }
    if (value.isObject() && value.size() == 0) {
      return "{}";
    }
    try {
      String quoted = MAPPER.writeValueAsString(value.asText());
      return YAML_SPECIAL.matcher(quoted).replaceAll(match ->
          Matcher.quoteReplacement(String.format(Locale.ROOT, "\\u%04X", (int) match.group().charAt(0))));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void checkKey(String key) {
    if (!key.matches("[A-Za-z_][A-Za-z0-9_\\-]*")) {
      throw new IllegalArgumentException("Unsupported YAML key: " + key);
    }
  }
}
