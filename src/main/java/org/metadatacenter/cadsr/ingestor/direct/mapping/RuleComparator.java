package org.metadatacenter.cadsr.ingestor.direct.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.constant.OntologyAndValueSetConstants;
import org.metadatacenter.cadsr.ingestor.direct.model.CodedEntry;
import org.metadatacenter.cadsr.ingestor.direct.model.ConstraintKind;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Compares the effective rules of a CEDAR field, held in its {@code _valueConstraints}, with a mapped definition.
 *
 * <p>Before rebinding, {@link #compare} tells whether the new rules would accept answers the field rejects today.
 * After binding, {@link #verifyProjection} checks that the server stored exactly the rules of the bound revision,
 * using the agreed projection: {@code datatype}, {@code unit} and {@code decimalPlaces} of a number appear as
 * {@code numberType}, {@code unitOfMeasure} and {@code decimalPlace}, explicit coded entries appear as
 * {@code classes} identified by {@code uri}, and the {@code datatype} of a temporal definition appears as
 * {@code temporalType}. Duration projects to {@code durationType}.
 *
 * <p>A verdict covers only the accepted answers. {@link #reviewReasons} reports what a verdict leaves out: rules the
 * comparison does not examine, answers whose meaning is not proved and defaults that may no longer hold.
 */
public final class RuleComparator {

  public enum Verdict {
    /** The new rules accept exactly the answers the current rules accept. */
    SAME,
    /** The new rules accept a subset. Existing answers outside it stop validating. */
    NARROWED,
    /** The new rules accept a superset. Refused unless widening is explicitly allowed. */
    WIDENED,
    /** Neither contains the other, or the rule family changed. Refused unless widening is explicitly allowed. */
    CHANGED,
    /** The current rules cannot be evaluated without an external lookup, such as a legacy value set. */
    UNVERIFIABLE
  }

  public record Comparison(Verdict verdict, List<String> details) {
    public boolean blocksWithoutOverride() {
      return verdict == Verdict.WIDENED || verdict == Verdict.CHANGED;
    }
  }

  private RuleComparator() {
  }

  public static Comparison compare(@Nullable JsonNode current, DomainMapping mapping) {
    List<String> details = new ArrayList<>();
    if (current == null || !current.isObject()) {
      details.add("The field has no value constraints today.");
      return new Comparison(Verdict.NARROWED, details);
    }
    if (current.has("durationType") && mapping.kind() != ConstraintKind.DURATION) {
      return new Comparison(Verdict.CHANGED, List.of("The field holds duration rules today."));
    }
    return switch (mapping.mappedKind()) {
      case CODED -> compareCoded(current, mapping, details);
      case STRING -> compareString(current, mapping, details);
      case NUMERIC -> compareNumeric(current, mapping, details);
      case BOOLEAN -> new Comparison(Verdict.CHANGED, List.of("Boolean plans cannot rebind existing fields."));
      case DURATION -> compareProjection(current, mapping);
      case TEMPORAL -> compareTemporal(current, mapping, details);
    };
  }

  /** Field settings that stay on the field when it is bound. The default is reviewed separately. */
  private static final Set<String> LOCAL_KEYS = Set.of("requiredValue", "recommendedValue", "multipleChoice",
      "defaultValue");

  /** The collection of the value sets the legacy importer generated. */
  private static final String LEGACY_COLLECTION = "CADSR-VS";

  /**
   * Why an existing field must be reviewed by a person before it is bound to this definition. An empty list means
   * that the verdict of {@link #compare} describes every effect of the binding. Permission to widen a field does not
   * cover these reasons, because they concern lost rules and changed meanings rather than additional answers.
   */
  public static List<String> reviewReasons(@Nullable JsonNode current, DomainMapping mapping) {
    List<String> reasons = new ArrayList<>();
    if (current == null || current.isNull()) {
      return reasons;
    }
    if (!current.isObject()) {
      reasons.add("The current rules cannot be read.");
      return reasons;
    }
    Set<String> compared = comparedKeys(mapping.mappedKind());
    for (var keys = current.fieldNames(); keys.hasNext();) {
      String key = keys.next();
      // An explicit false equals the default, so only a true flag adds a rule.
      boolean inactiveByDefault = key.equals("includeInactive") && current.path(key).isBoolean()
          && !current.path(key).booleanValue();
      if (!LOCAL_KEYS.contains(key) && !compared.contains(key) && hasAny(current, key) && !inactiveByDefault) {
        reasons.add("The comparison does not cover the current rule " + key + ", which the binding may lose.");
      }
    }
    if (mapping.mappedKind() == ConstraintKind.CODED) {
      reviewCollections(current, mapping, reasons);
      reviewAnswers(current, mapping, reasons);
    }
    reviewDefault(current, mapping, reasons);
    return reasons;
  }

  /** The rule keys whose presence or value {@link #compare} takes into account for a definition of this kind. */
  private static Set<String> comparedKeys(ConstraintKind kind) {
    return switch (kind) {
      case CODED -> Set.of("classes", "valueSets", "ontologies", "branches", "minLength", "maxLength", "regex",
          "numberType", "minValue", "maxValue", "temporalType");
      case STRING -> Set.of("minLength", "maxLength", "regex", "classes", "valueSets", "ontologies", "branches",
          "numberType", "literals", "temporalType");
      case NUMERIC -> Set.of("numberType", "minValue", "maxValue", "decimalPlace", "unitOfMeasure", "classes",
          "valueSets", "ontologies", "branches", "minLength", "maxLength", "literals", "temporalType");
      case TEMPORAL -> {
        Set<String> keys = new LinkedHashSet<>(List.of(NON_TEMPORAL_RULE_KEYS));
        keys.addAll(List.of("temporalType", "temporalGranularity", "timezoneEnabled"));
        yield keys;
      }
      case DURATION -> Set.of("durationType");
      case BOOLEAN -> Set.of();
    };
  }

  /** Only the legacy value set of this exact domain version is a documented source for an unverifiable rebinding. */
  private static void reviewCollections(JsonNode current, DomainMapping mapping, List<String> reasons) {
    for (String collection : List.of("ontologies", "branches")) {
      if (hasAny(current, collection)) {
        reasons.add("The current answers come from " + collection + ", whose members are unknown offline.");
      }
    }
    if (!hasAny(current, "valueSets")) {
      return;
    }
    JsonNode valueSets = current.path("valueSets");
    JsonNode only = valueSets.path(0);
    String domainIri = OntologyAndValueSetConstants.CADSR_VALUE_SETS_ONTOLOGY_IRI + "VD" + mapping.key().asString();
    if (!valueSets.isArray() || valueSets.size() != 1 || !LEGACY_COLLECTION.equals(text(only, "vsCollection"))
        || !domainIri.equals(text(only, "uri")) || only.has("version") || only.has("sourceSystem")) {
      reasons.add("The current value sets are not exactly the legacy value set of domain " + mapping.key().asString()
          + ".");
    }
    if (hasAny(only, "exclusions")) {
      reasons.add("The current value set excludes terms.");
    }
    if (hasAny(current, "classes")) {
      reasons.add("The field lists explicit answers beside its value set.");
    }
  }

  /** An answer keeps its meaning only when both its identifier and its label stay the same. */
  private static void reviewAnswers(JsonNode current, DomainMapping mapping, List<String> reasons) {
    Map<String, CodedEntry> members = new LinkedHashMap<>();
    Set<String> codes = new LinkedHashSet<>();
    for (CodedEntry entry : mapping.entries()) {
      if (entry.member()) {
        members.put(entry.iri(), entry);
        codes.add(entry.code());
      }
    }
    Set<String> codeOnly = new LinkedHashSet<>();
    Set<String> relabeled = new LinkedHashSet<>();
    for (JsonNode cls : current.path("classes")) {
      String uri = cls.path("uri").asText("");
      String label = text(cls, "label");
      String preferred = text(cls, "prefLabel");
      CodedEntry entry = members.get(uri);
      if (entry == null) {
        String code = preferred != null ? preferred : label;
        if (code != null && codes.contains(code)) {
          codeOnly.add(code + " (" + uri + ")");
        }
      } else if (!entry.label().equals(label)) {
        relabeled.add(uri + " from " + label + " to " + entry.label());
      } else if (preferred != null && !preferred.equals(label) && !preferred.equals(entry.code())) {
        relabeled.add(uri + " from preferred label " + preferred + " to " + entry.label());
      }
    }
    if (!codeOnly.isEmpty()) {
      reasons.add("Codes match under different identifiers, which does not prove their meaning: "
          + abbreviate(codeOnly) + ".");
    }
    if (!relabeled.isEmpty()) {
      reasons.add("Answer labels would change: " + abbreviate(relabeled) + ".");
    }
  }

  /** The default stays on the field, so it must remain a valid answer with the same meaning. */
  private static void reviewDefault(JsonNode current, DomainMapping mapping, List<String> reasons) {
    JsonNode preset = current.get("defaultValue");
    // CEDAR reads an empty text default as no default.
    if (preset == null || preset.isNull() || (preset.isTextual() && preset.asText().isEmpty())) {
      return;
    }
    if (mapping.mappedKind() == ConstraintKind.CODED) {
      String uri = text(preset, "termUri");
      String label = text(preset, "rdfs:label");
      if (mapping.entries().stream().noneMatch(entry -> entry.member() && Objects.equals(entry.iri(), uri)
          && Objects.equals(entry.label(), label))) {
        reasons.add("The default " + uri + " labeled " + label + " is not an answer of the definition with that label.");
      }
      return;
    }
    Verdict verdict = compare(current, mapping).verdict();
    if (verdict != Verdict.SAME && verdict != Verdict.WIDENED) {
      reasons.add("The default value is not proved valid under the new rules, which are " + verdict + ".");
    }
  }

  private static Comparison compareProjection(JsonNode current, DomainMapping mapping) {
    List<String> differences = verifyProjection(current, mapping);
    return new Comparison(differences.isEmpty() ? Verdict.SAME : Verdict.CHANGED, differences);
  }

  private static Comparison compareCoded(JsonNode current, DomainMapping mapping, List<String> details) {
    if (hasAny(current, "minLength", "maxLength", "regex", "numberType", "minValue", "maxValue", "temporalType")) {
      details.add("The field holds literal rules today and would hold coded rules.");
      return new Comparison(Verdict.CHANGED, details);
    }
    JsonNode classes = current.path("classes");
    long members = mapping.entries().stream().filter(CodedEntry::member).count();
    // Explicit classes add choices alongside an external collection. They cannot prove its membership.
    if (nonEmpty(current, "ontologies") || nonEmpty(current, "branches")
        || nonEmpty(current, "valueSets")) {
      for (JsonNode valueSet : current.path("valueSets")) {
        if (valueSet.has("numTerms") && valueSet.get("numTerms").asLong() < members) {
          details.add("The legacy value set lists " + valueSet.get("numTerms").asLong() + " terms and the new "
              + "definition " + members + " codes.");
        }
      }
      details.add("The current membership comes from an external collection and cannot be enumerated offline.");
      return new Comparison(Verdict.UNVERIFIABLE, details);
    }
    if (!classes.isArray() || classes.isEmpty()) {
      details.add("The field restricts no codes today.");
      return new Comparison(Verdict.NARROWED, details);
    }
    Set<String> newIris = new LinkedHashSet<>();
    Set<String> newCodes = new LinkedHashSet<>();
    for (CodedEntry entry : mapping.entries()) {
      if (entry.member()) {
        newIris.add(entry.iri());
        newCodes.add(entry.code());
      }
    }
    Set<String> currentIris = new LinkedHashSet<>();
    Set<String> currentCodes = new LinkedHashSet<>();
    for (JsonNode cls : classes) {
      currentIris.add(cls.path("uri").asText(""));
      // The legacy importer stored the submitted code as the preferred label of each listed class.
      currentCodes.add(cls.hasNonNull("prefLabel") ? cls.get("prefLabel").asText() : cls.path("label").asText(""));
    }
    boolean byIri = currentIris.stream().anyMatch(newIris::contains);
    if (!byIri && newCodes.size() < newIris.size()) {
      details.add("A submitted code has several meanings. Legacy labels cannot identify the answer.");
      return new Comparison(Verdict.UNVERIFIABLE, details);
    }
    return setVerdict(byIri ? currentIris : currentCodes, byIri ? newIris : newCodes, details,
        byIri ? "answer IRIs" : "codes");
  }

  private static Comparison setVerdict(Set<String> current, Set<String> proposed, List<String> details,
                                       String what) {
    Set<String> added = new LinkedHashSet<>(proposed);
    added.removeAll(current);
    Set<String> removed = new LinkedHashSet<>(current);
    removed.removeAll(proposed);
    if (!added.isEmpty()) {
      details.add("Added " + what + ": " + abbreviate(added));
    }
    if (!removed.isEmpty()) {
      details.add("Removed " + what + ": " + abbreviate(removed));
    }
    if (added.isEmpty() && removed.isEmpty()) {
      return new Comparison(Verdict.SAME, details);
    }
    if (added.isEmpty()) {
      return new Comparison(Verdict.NARROWED, details);
    }
    return new Comparison(removed.isEmpty() ? Verdict.WIDENED : Verdict.CHANGED, details);
  }

  private static Comparison compareString(JsonNode current, DomainMapping mapping, List<String> details) {
    if (hasAny(current, "classes", "valueSets", "ontologies", "branches", "numberType", "literals", "temporalType")) {
      details.add("The field holds a different rule family today.");
      return new Comparison(Verdict.CHANGED, details);
    }
    Bounds bounds = new Bounds(details);
    bounds.lowerBound("minLength", number(current, "minLength"), number(mapping.rules(), "minLength"));
    bounds.upperBound("maxLength", number(current, "maxLength"), number(mapping.rules(), "maxLength"));
    String before = text(current, "regex");
    String after = text(mapping.rules(), "regex");
    if (!Objects.equals(before, after)) {
      if (before == null) bounds.narrower = true;
      else if (after == null) bounds.wider = true;
      else bounds.changed = true;
      details.add("The text pattern would change from " + before + " to " + after + ".");
    }
    return bounds.verdict();
  }

  private static Comparison compareNumeric(JsonNode current, DomainMapping mapping, List<String> details) {
    if (hasAny(current, "classes", "valueSets", "ontologies", "branches", "minLength", "maxLength", "literals",
        "temporalType")) {
      details.add("The field holds a different rule family today.");
      return new Comparison(Verdict.CHANGED, details);
    }
    Bounds bounds = new Bounds(details);
    String currentType = text(current, "numberType");
    String newType = text(mapping.rules(), "datatype");
    if (currentType == null) {
      bounds.narrower = true;
      details.add("The field states no number type today and would accept only " + newType + ".");
    } else if (!currentType.equals(newType)) {
      bounds.changed = true;
      details.add("Number type " + currentType + " would become " + newType + ".");
    }
    bounds.lowerBound("minValue", number(current, "minValue"), number(mapping.rules(), "minValue"));
    bounds.upperBound("maxValue", number(current, "maxValue"), number(mapping.rules(), "maxValue"));
    bounds.upperBound("decimalPlace", number(current, "decimalPlace"), number(mapping.rules(), "decimalPlaces"));
    String currentUnit = text(current, "unitOfMeasure");
    String newUnit = text(mapping.rules(), "unit");
    if (!Objects.equals(currentUnit, newUnit)) {
      bounds.changed = true;
      details.add("Unit " + currentUnit + " would become " + newUnit + ".");
    }
    return bounds.verdict();
  }

  /** The rule keys of every other family. A temporal field holds none of them. */
  private static final String[] NON_TEMPORAL_RULE_KEYS = {"classes", "valueSets", "ontologies", "branches",
      "literals", "minLength", "maxLength", "regex", "numberType", "minValue", "maxValue", "decimalPlace",
      "unitOfMeasure"};

  private static Comparison compareTemporal(JsonNode current, DomainMapping mapping, List<String> details) {
    if (mapping.mappedRules().has("granularity") || current.has("temporalGranularity")
        || current.has("timezoneEnabled")) {
      return compareProjection(current, mapping);
    }
    if (hasAny(current, NON_TEMPORAL_RULE_KEYS)) {
      details.add("The field holds a different rule family today.");
      return new Comparison(Verdict.CHANGED, details);
    }
    String currentType = text(current, "temporalType");
    String newType = text(mapping.rules(), "datatype");
    if (currentType == null) {
      details.add("The field states no temporal type today and would accept only " + newType + ".");
      return new Comparison(Verdict.NARROWED, details);
    }
    if (!currentType.equals(newType)) {
      details.add("Temporal type " + currentType + " would become " + newType + ".");
      return new Comparison(Verdict.CHANGED, details);
    }
    return new Comparison(Verdict.SAME, details);
  }

  /** Accumulates whether each bound became looser or tighter. */
  private static final class Bounds {
    private final List<String> details;
    boolean wider;
    boolean narrower;
    boolean changed;

    Bounds(List<String> details) {
      this.details = details;
    }

    void lowerBound(String name, @Nullable BigDecimal current, @Nullable BigDecimal proposed) {
      compare(name, current, proposed, true);
    }

    void upperBound(String name, @Nullable BigDecimal current, @Nullable BigDecimal proposed) {
      compare(name, current, proposed, false);
    }

    private void compare(String name, @Nullable BigDecimal current, @Nullable BigDecimal proposed, boolean lower) {
      if (Objects.equals(current == null ? null : current.stripTrailingZeros(),
          proposed == null ? null : proposed.stripTrailingZeros())) {
        return;
      }
      details.add(name + " " + current + " would become " + proposed + ".");
      if (current == null) {
        narrower = true;
      } else if (proposed == null) {
        wider = true;
      } else if (lower ? proposed.compareTo(current) < 0 : proposed.compareTo(current) > 0) {
        wider = true;
      } else {
        narrower = true;
      }
    }

    Comparison verdict() {
      if (changed || (wider && narrower)) {
        return new Comparison(Verdict.CHANGED, details);
      }
      if (wider) {
        return new Comparison(Verdict.WIDENED, details);
      }
      return new Comparison(narrower ? Verdict.NARROWED : Verdict.SAME, details);
    }
  }

  /**
   * The differences between the effective rules stored on a bound field and the rules of the definition it binds.
   * An empty list means the stored projection matches.
   */
  public static List<String> verifyProjection(@Nullable JsonNode stored, DomainMapping mapping) {
    List<String> problems = new ArrayList<>();
    if (stored == null || !stored.isObject()) {
      problems.add("The field stores no effective rules.");
      return problems;
    }
    ConstraintKind kind = mapping.mappedKind();
    switch (kind) {
      case CODED -> {
        Map<String, String> expected = new LinkedHashMap<>();
        for (CodedEntry entry : mapping.entries()) {
          if (entry.member()) {
            expected.put(entry.iri(), entry.label());
          }
        }
        Map<String, String> actual = new LinkedHashMap<>();
        for (JsonNode cls : stored.path("classes")) {
          String uri = cls.path("uri").asText("");
          if (mapping.hasCodeCollisions() && actual.containsKey(uri)) {
            problems.add("More than one stored label row for code " + uri + ".");
          }
          actual.put(uri, cls.path("label").asText(null));
        }
        if (!expected.keySet().equals(actual.keySet())) {
          Set<String> missing = new LinkedHashSet<>(expected.keySet());
          missing.removeAll(actual.keySet());
          Set<String> extra = new LinkedHashSet<>(actual.keySet());
          extra.removeAll(expected.keySet());
          problems.add("Stored codes differ. Missing: " + abbreviate(missing) + ". Extra: " + abbreviate(extra) + ".");
        } else {
          expected.forEach((iri, label) -> {
            if (!Objects.equals(label, actual.get(iri))) {
              problems.add("Label of " + iri + " is stored as " + actual.get(iri) + ", expected " + label + ".");
            }
          });
        }
        for (String other : List.of("valueSets", "ontologies", "branches")) {
          if (nonEmpty(stored, other)) {
            problems.add("The field also stores " + other + ".");
          }
        }
      }
      case STRING -> {
        equalNumber(problems, "minLength", number(stored, "minLength"), number(mapping.rules(), "minLength"));
        equalNumber(problems, "maxLength", number(stored, "maxLength"), number(mapping.rules(), "maxLength"));
        if (!Objects.equals(text(stored, "regex"), text(mapping.rules(), "regex"))) {
          problems.add("The field pattern differs from the definition.");
        }
      }
      case NUMERIC -> {
        if (!Objects.equals(text(stored, "numberType"), text(mapping.rules(), "datatype"))) {
          problems.add("numberType is " + text(stored, "numberType") + ", expected "
              + text(mapping.rules(), "datatype") + ".");
        }
        equalNumber(problems, "minValue", number(stored, "minValue"), number(mapping.rules(), "minValue"));
        equalNumber(problems, "maxValue", number(stored, "maxValue"), number(mapping.rules(), "maxValue"));
        equalNumber(problems, "decimalPlace", number(stored, "decimalPlace"), number(mapping.rules(), "decimalPlaces"));
        if (!Objects.equals(text(stored, "unitOfMeasure"), text(mapping.rules(), "unit"))) {
          problems.add("unitOfMeasure is " + text(stored, "unitOfMeasure") + ", expected "
              + text(mapping.rules(), "unit") + ".");
        }
      }
      case DURATION -> {
        if (!mapping.mappedRules().required("datatype").equals(stored.get("durationType"))) {
          problems.add("Expected durationType xsd:duration.");
        }
        stored.fieldNames().forEachRemaining(key -> {
          if (!Set.of("durationType", "defaultValue", "requiredValue", "multipleChoice", "recommendedValue")
              .contains(key)) problems.add("Unexpected duration rule " + key + ".");
        });
      }
      case TEMPORAL -> {
        if (!Objects.equals(stored.get("temporalGranularity"), mapping.mappedRules().get("granularity"))
            || !Objects.equals(stored.get("timezoneEnabled"), mapping.mappedRules().get("timezoneEnabled"))) {
          problems.add("Temporal precision or time-zone policy differs from the definition.");
        }
        // The exact projected type, compared case-sensitively, and no rule of another family beside it.
        if (!Objects.equals(text(stored, "temporalType"), text(mapping.rules(), "datatype"))) {
          problems.add("temporalType is " + text(stored, "temporalType") + ", expected "
              + text(mapping.rules(), "datatype") + ".");
        }
        for (String other : NON_TEMPORAL_RULE_KEYS) {
          if (hasAny(stored, other)) {
            problems.add("The field also stores " + other + ".");
          }
        }
      }
      default -> problems.add("Unknown definition kind.");
    }
    if (kind != ConstraintKind.DURATION && hasAny(stored, "durationType", "coarsestGranularity", "finestGranularity")) {
      problems.add("Unexpected duration rules.");
    }
    if (kind != ConstraintKind.TEMPORAL && stored.hasNonNull("temporalType")) {
      problems.add("The field stores temporalType " + text(stored, "temporalType") + ", which a "
          + kind.name().toLowerCase(Locale.ROOT) + " definition does not project.");
    }
    return problems;
  }

  private static void equalNumber(List<String> problems, String name, @Nullable BigDecimal stored,
                                  @Nullable BigDecimal expected) {
    if (stored == null && expected == null) {
      return;
    }
    if (stored == null || expected == null || stored.compareTo(expected) != 0) {
      problems.add(name + " is " + stored + ", expected " + expected + ".");
    }
  }

  private static boolean hasAny(JsonNode node, String... names) {
    for (String name : names) {
      JsonNode value = node.get(name);
      if (value != null && !value.isNull() && !(value.isArray() && value.isEmpty())) {
        return true;
      }
    }
    return false;
  }

  private static boolean nonEmpty(JsonNode node, String name) {
    JsonNode value = node.get(name);
    return value != null && value.isArray() && !value.isEmpty();
  }

  private static @Nullable BigDecimal number(@Nullable JsonNode node, String name) {
    JsonNode value = node == null ? null : node.get(name);
    if (value == null || value.isNull()) {
      return null;
    }
    if (value.isNumber()) {
      return value.decimalValue();
    }
    try {
      return new BigDecimal(value.asText().trim());
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static @Nullable String text(@Nullable JsonNode node, String name) {
    JsonNode value = node == null ? null : node.get(name);
    return value == null || value.isNull() ? null : value.asText();
  }

  private static String abbreviate(Set<String> values) {
    List<String> list = new ArrayList<>(values);
    if (list.size() <= 10) {
      return list.toString();
    }
    return list.subList(0, 10) + " and " + (list.size() - 10) + " more";
  }
}
