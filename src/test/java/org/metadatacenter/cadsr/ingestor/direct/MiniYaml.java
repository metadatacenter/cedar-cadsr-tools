package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the block YAML subset the importer's emitter writes: nested mappings, sequences of scalars or mappings, and
 * scalars that are double-quoted JSON strings, numbers, booleans, null, {} or []. Tests use it to check that what
 * the importer sends parses to the intended tree.
 */
final class MiniYaml {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final JsonNodeFactory F = JsonNodeFactory.instance;

  private record Line(int indent, String text) {
  }

  private final List<Line> lines = new ArrayList<>();
  private int position;

  private MiniYaml(String yaml) {
    for (String raw : yaml.split("\n")) {
      if (raw.isBlank()) {
        continue;
      }
      int indent = 0;
      while (indent < raw.length() && raw.charAt(indent) == ' ') {
        indent++;
      }
      lines.add(new Line(indent, raw.substring(indent)));
    }
  }

  static ObjectNode parse(String yaml) {
    MiniYaml parser = new MiniYaml(yaml);
    ObjectNode root = parser.mapping(0);
    if (parser.position != parser.lines.size()) {
      throw new IllegalArgumentException("Unparsed YAML from line " + parser.position);
    }
    return root;
  }

  private ObjectNode mapping(int indent) {
    ObjectNode node = F.objectNode();
    while (position < lines.size() && lines.get(position).indent() == indent
        && !lines.get(position).text().startsWith("- ")) {
      String text = lines.get(position).text();
      int colon = text.indexOf(':');
      String key = text.substring(0, colon);
      String rest = text.substring(colon + 1).trim();
      position++;
      if (node.has(key)) {
        throw new IllegalArgumentException("Duplicate key " + key);
      }
      if (rest.isEmpty()) {
        Line next = lines.get(position);
        node.set(key, next.text().startsWith("- ") ? sequence(next.indent()) : mapping(next.indent()));
      } else {
        node.set(key, scalar(rest));
      }
    }
    return node;
  }

  private ArrayNode sequence(int indent) {
    ArrayNode array = F.arrayNode();
    while (position < lines.size() && lines.get(position).indent() == indent
        && lines.get(position).text().startsWith("- ")) {
      String item = lines.get(position).text().substring(2);
      if (item.matches("[A-Za-z_][A-Za-z0-9_\\-]*:.*")) {
        lines.set(position, new Line(indent + 2, item));
        array.add(mapping(indent + 2));
      } else {
        position++;
        array.add(scalar(item));
      }
    }
    return array;
  }

  private static JsonNode scalar(String text) {
    try {
      if (text.startsWith("\"")) {
        return F.textNode(MAPPER.readValue(text, String.class));
      }
      switch (text) {
        case "null" -> {
          return F.nullNode();
        }
        case "true", "false" -> {
          return F.booleanNode(Boolean.parseBoolean(text));
        }
        case "{}" -> {
          return F.objectNode();
        }
        case "[]" -> {
          return F.arrayNode();
        }
        default -> {
          return F.numberNode(new BigDecimal(text));
        }
      }
    } catch (Exception e) {
      throw new IllegalArgumentException("Unsupported scalar: " + text, e);
    }
  }
}
