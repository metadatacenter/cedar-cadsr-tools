package org.metadatacenter.cadsr.ingestor.direct.mapping;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Canonical JSON and digests. Object keys are sorted, numbers are compared by value rather than spelling and the
 * output has no insignificant whitespace, so equal content always produces equal text and equal digests.
 */
public final class Canonical {

  /** The rule keys of a standalone definition that the digest covers. */
  public static final Set<String> RULE_KEYS = Set.of(
      "datatype", "minLength", "maxLength", "regex", "minValue", "maxValue", "decimalPlaces", "unit", "values",
      "granularity", "timezoneEnabled", "coarsestGranularity", "finestGranularity");

  /** The keys of an explicit coded entry that the digest covers. */
  public static final Set<String> CODED_ENTRY_KEYS = Set.of(
      "type", "sourceAcronym", "termIri", "termType", "termLabel");

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final JsonNodeFactory F = JsonNodeFactory.instance;

  private Canonical() {
  }

  /** A copy with object keys sorted at every level and numbers normalized to their shortest plain value. */
  public static JsonNode sorted(@Nullable JsonNode node) {
    if (node == null || node.isNull() || node.isMissingNode()) {
      return F.nullNode();
    }
    if (node.isObject()) {
      ObjectNode out = F.objectNode();
      Set<String> names = new TreeSet<>();
      node.fieldNames().forEachRemaining(names::add);
      for (String name : names) {
        out.set(name, sorted(node.get(name)));
      }
      return out;
    }
    if (node.isArray()) {
      ArrayNode out = F.arrayNode();
      node.forEach(element -> out.add(sorted(element)));
      return out;
    }
    if (node.isNumber()) {
      BigDecimal value = node.decimalValue().stripTrailingZeros();
      if (value.scale() < 0) {
        value = value.setScale(0);
      }
      return F.numberNode(value);
    }
    return node.deepCopy();
  }

  public static String text(@Nullable JsonNode node) {
    try {
      return MAPPER.writeValueAsString(sorted(node));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * The digest of the rule portion of a definition or a stored {@code _valueConstraints} body of a value constraint.
   * Only the rule keys and the coded-entry keys participate, so metadata and keys a server adds do not change it.
   * Coded entries are compared as a set: their order is presentation, not membership.
   */
  public static String ruleDigest(@Nullable JsonNode rules) {
    return "sha256:" + sha256(text(ruleProjection(rules)));
  }

  /** The projection of a rule body onto the keys {@link #ruleDigest} covers. */
  public static ObjectNode ruleProjection(@Nullable JsonNode rules) {
    ObjectNode out = F.objectNode();
    if (rules == null || !rules.isObject()) {
      return out;
    }
    Iterator<String> names = rules.fieldNames();
    while (names.hasNext()) {
      String name = names.next();
      if (!RULE_KEYS.contains(name) || rules.get(name).isNull()) {
        continue;
      }
      if (name.equals("values")) {
        List<String> entries = new ArrayList<>();
        for (JsonNode entry : rules.get("values")) {
          ObjectNode projected = F.objectNode();
          entry.fieldNames().forEachRemaining(key -> {
            if (CODED_ENTRY_KEYS.contains(key) && !entry.get(key).isNull()) {
              projected.set(key, entry.get(key));
            }
          });
          entries.add(text(projected));
        }
        entries.sort(String::compareTo);
        ArrayNode array = out.putArray("values");
        for (String entry : entries) {
          array.add(parse(entry));
        }
      } else {
        out.set(name, rules.get(name));
      }
    }
    return (ObjectNode) sorted(out);
  }

  public static JsonNode parse(String json) {
    try {
      return MAPPER.readTree(json);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException(e);
    }
  }

  public static String sha256(String text) {
    return sha256(text.getBytes(StandardCharsets.UTF_8));
  }

  public static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Lowercase hexadecimal SHA-1, as the legacy importer computes it. Used only to trace legacy identifiers. */
  public static String sha1(String text) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
