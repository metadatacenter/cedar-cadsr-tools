package org.metadatacenter.cadsr.ingestor.direct.mapping;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.direct.model.CodedEntry;
import org.metadatacenter.cadsr.ingestor.direct.source.SourcePermissibleValue;
import org.metadatacenter.cadsr.ingestor.direct.source.SourceValueDomain;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * A single submitted code with several value meaning identities in one source revision. The decision is about
 * what a new field can display. It never establishes which meaning was intended by an earlier response.
 */
record CodeCollision(String decision, @Nullable String label, List<SourcePermissibleValue> rows) {
  private static final DateTimeFormatter LEGACY_DATE = DateTimeFormatter.ofPattern("M/d/uuuu H:m:s", Locale.ROOT)
      .withResolverStyle(ResolverStyle.STRICT);

  /** Return null for an ordinary code, including repeated copies of the same meaning. */
  static @Nullable CodeCollision inspect(List<SourcePermissibleValue> rows) {
    if (rows.size() == 1 || rows.stream().map(Meaning::of).distinct().count() == 1) {
      return null;
    }
    if (rows.stream().anyMatch(r -> !present(r.valueMeaningId()) || !present(r.valueMeaningVersion()))) {
      return new CodeCollision("missing-meaning-identity", null, rows);
    }
    if (rows.stream().anyMatch(r -> !validInterval(r))) {
      return new CodeCollision("invalid-dates", null, rows);
    }
    List<SourcePermissibleValue> current = rows.stream().filter(r -> !r.isRetired()).toList();
    if (current.isEmpty()) {
      return new CodeCollision("no-current-meaning", null, rows);
    }
    if (current.stream().anyMatch(r -> !present(r.meaning()))) {
      return new CodeCollision("missing-current-label", null, rows);
    }
    SourcePermissibleValue first = current.get(0);
    if (current.size() == 1) {
      return new CodeCollision("sole-current", first.meaning(), rows);
    }
    // Every current row has a present label, checked above.
    String firstLabel = Objects.requireNonNull(first.meaning());
    if (!current.stream().allMatch(r -> firstLabel.toLowerCase(Locale.ROOT)
        .equals(Objects.requireNonNull(r.meaning()).toLowerCase(Locale.ROOT)))) {
      return new CodeCollision("different-current-labels", null, rows);
    }
    // completeMapping(first) guarantees non-null concepts and origin on the first row.
    if (!completeMapping(first) || !current.stream().allMatch(r ->
        Objects.equals(first.concepts(), r.concepts()) && Objects.equals(first.conceptOrigin(), r.conceptOrigin())
            && Objects.equals(first.conceptDisplayOrder(), r.conceptDisplayOrder()))) {
      return new CodeCollision("different-or-missing-concepts", null, rows);
    }
    // Prefer an attested spelling identical to the code, then a stable spelling independent of XML row order.
    String label = current.stream().map(SourcePermissibleValue::meaning)
        .min(Comparator.comparing((String s) -> !s.equals(first.code())).thenComparing(Comparator.naturalOrder()))
        .orElseThrow();
    return new CodeCollision("shared-display", label, rows);
  }

  boolean blocked() {
    return label == null;
  }

  // inspect checks identity, dates and current labels before either of these two decisions.
  boolean canSeparate() {
    return (decision.equals("different-current-labels") || decision.equals("different-or-missing-concepts"))
        && rows.stream().noneMatch(SourcePermissibleValue::isRetired)
        && rows.stream().map(Meaning::of).distinct().count() == rows.size();
  }

  List<CodedEntry> separateEntries(String namespace, String domainPublicId) {
    if (!canSeparate()) throw new IllegalStateException("Cannot identify each current value meaning");
    var counts = new HashMap<String, Integer>();
    for (var row : rows) counts.merge(labelKey(row), 1, Integer::sum);
    return rows.stream().sorted(Comparator.comparing((SourcePermissibleValue r) -> Objects.requireNonNull(r.valueMeaningId()))
        .thenComparing(r -> Objects.requireNonNull(r.valueMeaningVersion()))).map(row -> {
          String code = Objects.requireNonNull(row.code());
          String id = Objects.requireNonNull(row.valueMeaningId());
          String version = Objects.requireNonNull(row.valueMeaningVersion());
          String label = Objects.requireNonNull(row.meaning());
          if (counts.getOrDefault(labelKey(row), 0) > 1) label += " [caDSR VM " + id + " v" + version + "]";
          String iri = CodeIris.meaningIri(namespace, domainPublicId, id, version, code);
          return new CodedEntry(code, iri, label, row.meaningDescription(), id, version,
              DomainMapper.splitConcepts(row.concepts()), row.concepts(), row.conceptOrigin(),
              row.beginDate(), null, row.alternateDefinitions(), List.of(), row.sourceOrder(), true);
        }).toList();
  }

  private static String labelKey(SourcePermissibleValue row) {
    return Objects.requireNonNull(row.meaning()).toLowerCase(Locale.ROOT);
  }

  /** All historical identifiers stay in the per-row evidence, never in the current answer's legacy aliases. */
  CodedEntry entry(String iri) {
    if (label == null) throw new IllegalStateException("The code has no agreed display");
    SourcePermissibleValue active = rows.stream().filter(r -> !r.isRetired()).findFirst().orElseThrow();
    boolean single = decision.equals("sole-current");
    // DomainMapper groups rows by code only after refusing a missing or empty code.
    String code = Objects.requireNonNull(active.code());
    return new CodedEntry(code, iri, label, single ? active.meaningDescription() : null,
        single ? active.valueMeaningId() : null, single ? active.valueMeaningVersion() : null,
        DomainMapper.splitConcepts(active.concepts()), active.concepts(), active.conceptOrigin(),
        single ? active.beginDate() : null, null, single ? active.alternateDefinitions() : List.of(), List.of(),
        active.sourceOrder(), true);
  }

  ObjectNode evidence(SourceValueDomain domain) {
    ObjectNode result = JsonNodeFactory.instance.objectNode();
    result.put("code", rows.get(0).code());
    result.put("decision", decision);
    result.put("label", label);
    ArrayNode values = result.putArray("rows");
    for (SourcePermissibleValue row : rows) {
      ObjectNode v = values.addObject();
      v.put("sourceOrder", row.sourceOrder());
      v.put("valueMeaningId", row.valueMeaningId());
      v.put("valueMeaningVersion", row.valueMeaningVersion());
      v.put("label", row.meaning());
      v.put("meaningDescription", row.meaningDescription());
      v.put("conceptsRaw", row.concepts());
      v.put("conceptOrigin", row.conceptOrigin());
      v.put("conceptDisplayOrder", row.conceptDisplayOrder());
      v.put("beginDate", row.beginDate());
      v.put("endDate", row.endDate());
      v.put("retired", row.isRetired());
      v.put("legacyValueId", LegacyAnswerIds.legacyValueId(domain, row));
      row.alternateDefinitions().forEach(v.putArray("alternateDefinitions")::add);
    }
    return result;
  }

  private static boolean present(@Nullable String s) {
    return s != null && !s.isBlank() && s.indexOf('\uFFFD') < 0;
  }

  private static boolean completeMapping(SourcePermissibleValue row) {
    String rawConcepts = row.concepts();
    String rawOrigin = row.conceptOrigin();
    if (rawConcepts == null || rawOrigin == null || !present(rawConcepts) || !present(rawOrigin)) return false;
    String[] concepts = rawConcepts.split("[,:]", -1);
    String[] systems = rawOrigin.split(",", -1);
    if (concepts.length != systems.length) return false;
    // A compound mapping needs one explicit position per component, with no duplicates or gaps.
    if (row.conceptDisplayOrder() == null) return concepts.length == 1;
    String[] positions = row.conceptDisplayOrder().split(",", -1);
    if (positions.length != concepts.length) return false;
    var remaining = new java.util.HashSet<String>();
    for (int i = 0; i < positions.length; i++) remaining.add(String.valueOf(i));
    for (String token : positions) {
      if (!remaining.remove(token.strip())) return false;
    }
    for (int i = 0; i < concepts.length; i++) {
      if (concepts[i].isBlank() || systems[i].isBlank()) return false;
    }
    return true;
  }

  private static boolean validInterval(SourcePermissibleValue row) {
    try {
      LocalDateTime begin = row.beginDate() == null ? null : date(row.beginDate());
      LocalDateTime end = row.endDate() == null ? null : date(row.endDate());
      return begin == null || end == null || !end.isBefore(begin);
    } catch (DateTimeParseException invalid) {
      return false;
    }
  }

  private static LocalDateTime date(String value) {
    return value.contains("/") ? LocalDateTime.parse(value, LEGACY_DATE) : LocalDate.parse(value).atStartOfDay();
  }

  private record Meaning(@Nullable String id, @Nullable String version, @Nullable String fallbackLabel) {
    static Meaning of(SourcePermissibleValue row) {
      return row.valueMeaningId() == null ? new Meaning(null, null, row.meaning())
          : new Meaning(row.valueMeaningId(), row.valueMeaningVersion(), null);
    }
  }
}
