package org.metadatacenter.cadsr.ingestor.direct.mapping;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.cde.CadsrConstants;
import org.metadatacenter.cadsr.ingestor.direct.model.CodedEntry;
import org.metadatacenter.cadsr.ingestor.direct.model.ConstraintKind;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.source.BooleanReview;
import org.metadatacenter.cadsr.ingestor.direct.source.SourcePermissibleValue;
import org.metadatacenter.cadsr.ingestor.direct.source.SourceValueDomain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Maps one caDSR value domain record to a standalone value-constraint definition, or refuses it with a reason.
 *
 * <p>The mapping never widens. A rule the source states but the definition cannot carry is either refused, when
 * dropping it would accept answers the source forbids and the legacy importer enforced, or reported as a warning,
 * when the legacy importer did not enforce it either. An empty or ambiguous permissible value list is refused rather
 * than published as an unconstrained definition.
 *
 * <p>String and numeric datatype classes follow the legacy importer's lists in {@link CadsrConstants}. A temporal
 * domain maps only when its caDSR datatype names a calendar date, a time of day or a date and time without doubt.
 * Ambiguous datatypes, durations and intervals are refused by default. One reviewed duration domain can opt in
 * to native duration or a text constraint. Only reviewed Boolean domains can opt into offline plans. URI domains are
 * refused. The bulk XML also names two scalar datatypes absent from the legacy lists.
 */
public final class DomainMapper {

  public static final String ENUMERATED = "Enumerated";
  public static final String NON_ENUMERATED = "NonEnumerated";

  private static final JsonNodeFactory F = JsonNodeFactory.instance;
  private static final String XSD_DECIMAL = "xsd:decimal";
  private static final String XSD_INT = "xsd:int";
  private static final String XSD_LONG = "xsd:long";
  private static final String XSD_SHORT = "xsd:short";
  private static final String XSD_BYTE = "xsd:byte";
  private static final String XSD_FLOAT = "xsd:float";
  private static final String XSD_DOUBLE = "xsd:double";
  private static final Set<String> INTEGER_TYPES = Set.of(XSD_INT, XSD_LONG, XSD_SHORT, XSD_BYTE);

  /** caDSR datatypes that name exactly one temporal type, with that type. Matched by exact spelling. */
  static final Map<String, String> TEMPORAL_TYPES = Map.of(
      CadsrConstants.DATE, TemporalFields.XSD_DATE,
      CadsrConstants.TIME, TemporalFields.XSD_TIME,
      CadsrConstants.DATE_TIME, TemporalFields.XSD_DATETIME,
      CadsrConstants.DATETIME, TemporalFields.XSD_DATETIME,
      CadsrConstants.XSD_DATETIME, TemporalFields.XSD_DATETIME,
      CadsrConstants.JAVA_TIMESTAMP, TemporalFields.XSD_DATETIME);

  /**
   * Point-in-time datatypes whose precision varies or whose usage mixes dates and timestamps. A Java date is an
   * instant, and the ISO 21090 and HL7 timestamp flavors allow reduced precision or disagree with the legacy mapping.
   */
  static final Set<String> AMBIGUOUS_TEMPORAL = Set.of(
      CadsrConstants.JAVA_DATE, CadsrConstants.HL7TSV3, CadsrConstants.ISO21090TSV1,
      CadsrConstants.ISO21090TSDATFLV1, CadsrConstants.ISO21090TSDTTIV1, CadsrConstants.ISO21090TSDTTIFLV1,
      CadsrConstants.ISO21090TSDATEV1, CadsrConstants.ISO21090TSBIRTHV1, CadsrConstants.HL7TSDATETIMEV3,
      CadsrConstants.HL7TSDATEFULLV3);

  /** Quantities and ratios of time. They measure a duration rather than identify a point in time. */
  static final Set<String> DURATION_TEMPORAL = Set.of(
      CadsrConstants.ISO21090PQTIMEV1, CadsrConstants.HL7PQTIMEV3, CadsrConstants.HL7URGPQTIMEV3,
      CadsrConstants.HL7RTOPQPQTIMEV3, CadsrConstants.HL7RTOINTNONNEGPQTIM);

  // A CEDAR input convention. The XML supplies examples, but no lexical grammar or fixed unit.
  private static final String QUANTITY = "[0-9]+(?:[.][0-9]+)? +(?:millisecond|second|minute|hour|day|week|month|year)s?";
  private static final String DURATION_TEXT = "^" + QUANTITY + "(?:, *" + QUANTITY + ")*$";

  /** Intervals of points in time. */
  static final Set<String> INTERVAL_TEMPORAL = Set.of(
      CadsrConstants.HL7IVLTSDATEFULLV3, CadsrConstants.HL7IVLTSDATETIMEV3, CadsrConstants.HL7IVLTSDATEV3,
      CadsrConstants.HL7IVLEXPRTSDATETIME);

  private final ImportOptions options;

  public DomainMapper(ImportOptions options) {
    this.options = Objects.requireNonNull(options);
  }

  public DomainMapping map(SourceValueDomain domain) {
    if (domain.publicId() == null || domain.version() == null) {
      throw new IllegalArgumentException("A value domain key needs a public ID and a version");
    }
    DomainKey key = new DomainKey(domain.publicId(), domain.version());
    String name = definitionName(domain, key);
    String description = domain.preferredDefinition() != null ? domain.preferredDefinition()
        : "caDSR value domain " + key.publicId() + " version " + key.version() + ".";
    List<Finding> findings = new ArrayList<>();
    String type = domain.valueDomainType();
    if (ENUMERATED.equals(type)) {
      return mapCoded(domain, key, name, description, findings);
    }
    if ("Enumerated by Reference".equals(type)) {
      return DomainMapping.unsupported(key, name, "external-enumeration-unresolved",
          "Enumerated by Reference requires an authoritative expansion. The " + domain.permissibleValues().size()
              + " supplied rows may contain links and fallback values. They cannot establish the allowed list.",
          findings);
    }
    // The public NCI bulk export hyphenates this name. The older CDE examples omit the hyphen.
    if (!NON_ENUMERATED.equals(type) && !"Non-enumerated".equals(type)) {
      return DomainMapping.unsupported(key, name, "unknown-value-domain-type",
          "The value domain type '" + type + "' is neither Enumerated nor NonEnumerated.", findings);
    }
    if (options.nativeBoolean() && BooleanReview.matches(domain.datatype())) {
      String problem = BooleanReview.problem(domain);
      if (problem != null) {
        return DomainMapping.unsupported(key, name, "boolean-review-required",
            "Datatype '" + domain.datatype() + "': " + problem, findings);
      }
      ObjectNode rules = F.objectNode().put("datatype", ConstraintKind.BOOLEAN.fixedDatatype());
      ObjectNode source = F.objectNode().put("datatype", domain.datatype()).put("valueDomainType", type)
          .put("contextName", domain.contextName()).put("workflowStatus", domain.workflowStatus());
      return new DomainMapping(key, DomainMapping.Status.MAPPED, ConstraintKind.BOOLEAN, name, description,
          rules, Canonical.ruleDigest(rules), List.of(), null, null, findings, null, source);
    }
    if (BulkScalar.matches(domain.datatype())) {
      DomainMapping refusal = BulkScalar.check(domain, key, name, findings);
      if (refusal != null) {
        return refusal;
      }
      DomainMapping result = BulkScalar.SAS_CHAR.equals(domain.datatype())
          ? mapString(domain, key, name, description, findings)
          : mapNumeric(domain, key, name, description, findings);
      return BulkScalar.withSource(result, domain);
    }
    if (!domain.permissibleValues().isEmpty()) {
      findings.add(Finding.warning("permissible-values-ignored", key.subject(),
          "A non-enumerated domain lists " + domain.permissibleValues().size()
              + " permissible values. They are not enforced, as in the legacy importer."));
    }
    String datatype = domain.datatype();
    if (datatype == null) {
      return DomainMapping.unsupported(key, name, "datatype-missing", "The value domain has no datatype.", findings);
    }
    if (CadsrConstants.STRING_LIST.contains(datatype) || CadsrConstants.STRING_MAX_LENGTH_1_LIST.contains(datatype)) {
      return mapString(domain, key, name, description, findings);
    }
    if (CadsrConstants.ALL_NUMERIC_LIST.contains(datatype)) {
      return mapNumeric(domain, key, name, description, findings);
    }
    if (TEMPORAL_TYPES.containsKey(datatype)) {
      return mapTemporal(domain, key, name, description, TEMPORAL_TYPES.get(datatype), findings);
    }
    if (AMBIGUOUS_TEMPORAL.contains(datatype)) {
      return DomainMapping.unsupported(key, name, "temporal-datatype-ambiguous",
          "Datatype '" + datatype + "' can hold a date, a date and time, or a value of reduced precision. No single "
              + "temporal type represents it faithfully, so the domain is not converted.", findings);
    }
    if (DURATION_TEMPORAL.contains(datatype)) {
      if (options.duration() && reviewedDuration(key, domain)) {
        ObjectNode rules = F.objectNode().put("datatype", ConstraintKind.DURATION.fixedDatatype());
        ObjectNode source = F.objectNode().put("datatype", datatype).put("durationProfile", "xsd:duration");
        return new DomainMapping(key, DomainMapping.Status.MAPPED, ConstraintKind.DURATION, name, description,
            rules, Canonical.ruleDigest(rules), List.of(), null, null, findings, null, source);
      }
      if (options.durationText() && reviewedDuration(key, domain)) {
        ObjectNode rules = F.objectNode().put("datatype", ConstraintKind.STRING.fixedDatatype())
            .put("regex", DURATION_TEXT);
        ObjectNode source = F.objectNode().put("datatype", datatype).put("durationProfile", "quantity-text-v1");
        String guidance = "Enter a nonnegative number and a time unit in words, e.g. 2 months or 1 day, 2 hours.";
        findings.add(Finding.warning("duration-text-profile", key.subject(),
            "CEDAR applies a local text format to this variable-unit duration. " + guidance));
        return new DomainMapping(key, DomainMapping.Status.MAPPED, ConstraintKind.STRING, name,
            description + " " + guidance, rules, Canonical.ruleDigest(rules), List.of(), null, null, findings,
            null, source);
      }
      return DomainMapping.unsupported(key, name, "temporal-duration-unsupported",
          "Datatype '" + datatype + "' is a quantity or duration of time, not a point in time. A temporal "
              + "definition cannot represent it.", findings);
    }
    if (INTERVAL_TEMPORAL.contains(datatype)) {
      return DomainMapping.unsupported(key, name, "temporal-interval-unsupported",
          "Datatype '" + datatype + "' is an interval of time. A temporal definition holds one point in time.",
          findings);
    }
    if (CadsrConstants.ALL_TEMPORAL_LIST.contains(datatype)) {
      return DomainMapping.unsupported(key, name, "temporal-binding-unsupported",
          "Datatype '" + datatype + "' has no agreed temporal mapping.", findings);
    }
    if (CadsrConstants.ALL_BOOLEAN_LIST.contains(datatype)) {
      return DomainMapping.unsupported(key, name, "boolean-binding-unsupported",
          "Datatype '" + datatype + "' needs a literal enumeration, which cannot yet bind to a value constraint.",
          findings);
    }
    if (CadsrConstants.ALL_URI_LIST.contains(datatype)) {
      return DomainMapping.unsupported(key, name, "uri-binding-unsupported",
          "Datatype '" + datatype + "' maps to a link field, which cannot yet bind to a value constraint.", findings);
    }
    return DomainMapping.unsupported(key, name, "datatype-not-mapped",
        "Datatype '" + datatype + "' has no agreed mapping. The legacy importer refused it too.", findings);
  }

  static String definitionName(SourceValueDomain domain, DomainKey key) {
    String label = domain.longName() != null ? domain.longName()
        : domain.preferredName() != null ? domain.preferredName() : "caDSR value domain";
    return label + " (" + key.asString() + ")";
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Coded

  private DomainMapping mapCoded(SourceValueDomain domain, DomainKey key, String name, String description,
                                 List<Finding> findings) {
    String subject = key.subject();
    if (domain.permissibleValues().isEmpty()) {
      return DomainMapping.unsupported(key, name, "empty-enumeration",
          "The enumerated domain lists no permissible values. It is not published as an unconstrained definition.",
          findings);
    }
    Map<String, List<SourcePermissibleValue>> byCode = new LinkedHashMap<>();
    for (SourcePermissibleValue value : domain.permissibleValues()) {
      String code = value.code();
      if (code == null || code.isEmpty()) {
        return DomainMapping.unsupported(key, name, "empty-code",
            "Permissible value row " + (value.sourceOrder() + 1) + " has no code.", findings);
      }
      if (code.indexOf('�') >= 0) {
        return DomainMapping.unsupported(key, name, "code-altered-by-reader",
            "Permissible value row " + (value.sourceOrder() + 1)
                + " contains a character the source could not represent, so its exact code is unknown.", findings);
      }
      byCode.computeIfAbsent(code, c -> new ArrayList<>()).add(value);
    }

    // Inspect every collision before projecting any member. A blocked code withholds the entire domain.
    Map<String, CodeCollision> collisions = new LinkedHashMap<>();
    byCode.forEach((code, rows) -> {
      CodeCollision result = CodeCollision.inspect(rows);
      if (result != null) collisions.put(code, result);
    });
    ObjectNode source = null;
    if (!collisions.isEmpty()) {
      source = F.objectNode();
      ArrayNode evidence = source.putArray("codeCollisions");
      int blocked = 0;
      for (Map.Entry<String, CodeCollision> item : collisions.entrySet()) {
        CodeCollision collision = item.getValue();
        ObjectNode record = collision.evidence(domain);
        evidence.add(record);
        if (options.separateCodeMeanings() && collision.canSeparate()) {
          record.put("projection", "separate-meanings");
          findings.add(Finding.warning("code-separate-meanings", subject,
              "Code " + quote(item.getKey()) + " has distinct current meanings. Keep each full answer IRI. "
                  + "Past responses cannot be resolved by code alone."));
        } else if (collision.blocked()) {
          blocked++;
        } else {
          findings.add(Finding.warning("code-" + collision.decision(), subject,
              "Code " + quote(item.getKey()) + " has multiple source meanings. Its current display is "
                  + quote(collision.label()) + ". Review past responses separately."));
        }
      }
      if (blocked > 0) {
        String detail = blocked + " of " + collisions.size() + " repeated codes have no safe current display. "
            + "See source.codeCollisions for all candidates. No part of the domain is converted.";
        return new DomainMapping(key, DomainMapping.Status.UNSUPPORTED, null, name, null, null, null,
            List.of(), "ambiguous-code", detail, findings, null, source);
      }
    }

    List<CodedEntry> entries = new ArrayList<>();
    Map<String, List<String>> codesByLabel = new LinkedHashMap<>();
    Map<String, List<String>> codesByMeaning = new LinkedHashMap<>();
    int merged = 0;
    int retired = 0;
    for (Map.Entry<String, List<SourcePermissibleValue>> group : byCode.entrySet()) {
      String code = group.getKey();
      List<SourcePermissibleValue> rows = group.getValue();
      if (!code.equals(code.strip())) {
        findings.add(Finding.warning("code-has-surrounding-whitespace", subject,
            "Code " + quote(code) + " has leading or trailing whitespace. It is preserved exactly."));
      }
      CodeCollision collision = collisions.get(code);
      if (collision != null) {
        // The first pass refused the entire domain unless every blocked group can be separated.
        List<CodedEntry> answers = collision.blocked()
            ? collision.separateEntries(options.codeNamespace(), key.publicId())
            : List.of(collision.entry(CodeIris.iri(options.codeNamespace(), key.publicId(), code)));
        for (CodedEntry answer : answers) {
          entries.add(answer);
          codesByLabel.computeIfAbsent(answer.label(), l -> new ArrayList<>()).add(code);
          if (answer.valueMeaningId() != null) {
            codesByMeaning.computeIfAbsent(answer.valueMeaningId() + "v" + answer.valueMeaningVersion(),
                m -> new ArrayList<>()).add(code);
          }
        }
        continue;
      }
      SourcePermissibleValue first = rows.get(0);
      Set<String> alternates = new LinkedHashSet<>();
      Set<String> legacyIds = new LinkedHashSet<>();
      boolean detailsDiffer = false;
      for (SourcePermissibleValue row : rows) {
        alternates.addAll(row.alternateDefinitions());
        String legacy = LegacyAnswerIds.legacyValueId(domain, row);
        if (legacy != null) {
          legacyIds.add(legacy);
        }
        if (!Objects.equals(row.meaning(), first.meaning())
            || !Objects.equals(row.meaningDescription(), first.meaningDescription())
            || !Objects.equals(row.concepts(), first.concepts())
            || !Objects.equals(row.conceptOrigin(), first.conceptOrigin())
            || !Objects.equals(row.conceptDisplayOrder(), first.conceptDisplayOrder())
            || !Objects.equals(row.valueMeaningVersion(), first.valueMeaningVersion())
            || !Objects.equals(row.beginDate(), first.beginDate())
            || !Objects.equals(row.endDate(), first.endDate())) {
          detailsDiffer = true;
        }
      }
      if (rows.size() > 1) {
        merged += rows.size() - 1;
        if (detailsDiffer) {
          findings.add(Finding.warning("duplicate-rows-differ", subject,
              "Code " + quote(code) + " appears in " + rows.size()
                  + " rows of the same value meaning whose details differ. The first row's details are used."));
        }
        // The first row alone decides retirement. Report a current row that this choice overrides.
        if (first.isRetired() && rows.stream().anyMatch(row -> !row.isRetired())) {
          findings.add(Finding.warning("current-duplicate-row-ignored", subject,
              "Code " + quote(code) + " is retired in its first row but current in another row of the same value "
                  + "meaning. The first row is used, so the code is "
                  + (options.includeRetiredCodes() ? "kept but recorded as retired." : "excluded.")
                  + " Review the source before publishing."));
        }
      }
      String label = first.meaning();
      if (label == null) {
        label = code;
        findings.add(Finding.warning("label-missing-uses-code", subject,
            "Code " + quote(code) + " has no value meaning. Its code is offered as its label."));
      } else if (label.indexOf('\uFFFD') >= 0) {
        findings.add(Finding.warning("label-altered-by-reader", subject,
            "The label " + quote(label) + " of code " + quote(code) + " contains a character the source could not "
                + "represent, so its exact text is unknown. Review it before publishing."));
      }
      boolean member = options.includeRetiredCodes() || !first.isRetired();
      if (first.isRetired()) {
        retired++;
      }
      String iri = CodeIris.iri(options.codeNamespace(), key.publicId(), code);
      entries.add(new CodedEntry(code, iri, label, first.meaningDescription(), first.valueMeaningId(),
          first.valueMeaningVersion(), splitConcepts(first.concepts()), first.concepts(), first.conceptOrigin(),
          first.beginDate(), first.endDate(), new ArrayList<>(alternates), new ArrayList<>(legacyIds),
          first.sourceOrder(), member));
      codesByLabel.computeIfAbsent(label, l -> new ArrayList<>()).add(code);
      if (first.valueMeaningId() != null) {
        codesByMeaning.computeIfAbsent(first.valueMeaningId() + "v" + first.valueMeaningVersion(),
            m -> new ArrayList<>()).add(code);
      }
    }
    if (merged > 0) {
      findings.add(Finding.info("duplicate-rows-merged", subject,
          merged + " duplicate permissible value rows of the same code and value meaning were merged."));
    }
    codesByLabel.forEach((label, codes) -> {
      if (codes.size() > 1) {
        findings.add(Finding.info("shared-label", subject,
            "Distinct codes " + codes + " share the label " + quote(label) + ". Each keeps its own identity."));
      }
    });
    codesByMeaning.forEach((meaning, codes) -> {
      if (codes.size() > 1) {
        findings.add(Finding.info("shared-meaning", subject,
            "Distinct codes " + codes + " share value meaning " + meaning + ". Each keeps its own identity."));
      }
    });
    long members = entries.stream().filter(CodedEntry::member).count();
    if (retired > 0) {
      findings.add(options.includeRetiredCodes()
          ? Finding.info("retired-codes-kept", subject, retired + " retired codes remain members.")
          : Finding.warning("retired-codes-excluded", subject,
              retired + " retired codes are excluded. Existing answers that use them will no longer validate."));
    }
    if (members == 0) {
      return DomainMapping.unsupported(key, name, "no-current-codes",
          "Every code is retired and retired codes are excluded. An empty definition would be refused.", findings);
    }
    if (members > options.largeListThreshold()) {
      findings.add(Finding.info("large-list", subject, members + " codes."));
    }
    ObjectNode rules = F.objectNode();
    rules.put("datatype", ConstraintKind.CODED.fixedDatatype());
    ArrayNode values = rules.putArray("values");
    for (CodedEntry entry : entries) {
      if (!entry.member()) {
        continue;
      }
      ObjectNode value = values.addObject();
      value.put("type", "class");
      value.put("sourceAcronym", options.codeSourceAcronym());
      value.put("termIri", entry.iri());
      value.put("termType", "value");
      value.put("termLabel", entry.label());
    }
    return new DomainMapping(key, DomainMapping.Status.MAPPED, ConstraintKind.CODED, name, description, rules,
        Canonical.ruleDigest(rules), entries, null, null, findings, null, source);
  }

  static List<String> splitConcepts(@Nullable String raw) {
    List<String> concepts = new ArrayList<>();
    if (raw == null) {
      return concepts;
    }
    for (String part : raw.split("[,:]")) {
      String trimmed = part.trim();
      if (!trimmed.isEmpty()) {
        concepts.add(trimmed);
      }
    }
    return concepts;
  }

  // ---------------------------------------------------------------------------------------------------------------
  // String

  private DomainMapping mapString(SourceValueDomain domain, DomainKey key, String name, String description,
                                  List<Finding> findings) {
    String subject = key.subject();
    Integer minLength;
    Integer maxLength;
    try {
      minLength = nonNegativeInteger(domain.minimumLength());
      maxLength = nonNegativeInteger(domain.maximumLength());
    } catch (IllegalArgumentException e) {
      return DomainMapping.unsupported(key, name, "invalid-length", reason(e), findings);
    }
    if (CadsrConstants.STRING_MAX_LENGTH_1_LIST.contains(domain.datatype())) {
      if (maxLength != null && maxLength != 1) {
        findings.add(Finding.warning("character-length-overridden", subject,
            "Datatype " + domain.datatype() + " holds one character. The stated maximum length " + maxLength
                + " is replaced by 1, as in the legacy importer."));
      }
      maxLength = 1;
      if (minLength != null && minLength > 1) {
        return DomainMapping.unsupported(key, name, "inconsistent-length",
            "Minimum length " + minLength + " exceeds the single character the datatype holds.", findings);
      }
    }
    if (minLength != null && maxLength != null && minLength > maxLength) {
      return DomainMapping.unsupported(key, name, "inconsistent-length",
          "Minimum length " + minLength + " exceeds maximum length " + maxLength + ".", findings);
    }
    if (domain.displayFormat() != null) {
      findings.add(Finding.warning("display-format-not-enforced", subject,
          "Display format " + quote(domain.displayFormat())
              + " is not enforced. caDSR states no pattern, and none is invented."));
    }
    if (domain.minimumValue() != null || domain.maximumValue() != null || domain.decimalPlace() != null) {
      findings.add(Finding.warning("numeric-rules-ignored-for-string", subject,
          "Numeric bounds or precision on a string domain are not enforced, as in the legacy importer."));
    }
    ObjectNode rules = F.objectNode();
    rules.put("datatype", ConstraintKind.STRING.fixedDatatype());
    if (minLength != null) {
      rules.put("minLength", minLength);
    }
    if (maxLength != null) {
      rules.put("maxLength", maxLength);
    }
    if (minLength == null && maxLength == null) {
      findings.add(Finding.info("string-without-rules", subject,
          "The domain states no length. The definition accepts any string, as the source does."));
    }
    return new DomainMapping(key, DomainMapping.Status.MAPPED, ConstraintKind.STRING, name, description, rules,
        Canonical.ruleDigest(rules), List.of(), null, null, findings);
  }

  // Guard the exact reviewed source revision. A fixed unit, mask, precision or range needs a separate mapping.
  private static boolean reviewedDuration(DomainKey key, SourceValueDomain domain) {
    return key.equals(new DomainKey("2848092", "1")) && CadsrConstants.ISO21090PQTIMEV1.equals(domain.datatype())
        && domain.permissibleValues().isEmpty() && domain.unitOfMeasure() == null && domain.displayFormat() == null
        && domain.minimumLength() == null && domain.maximumLength() == null && domain.decimalPlace() == null
        && domain.minimumValue() == null && domain.maximumValue() == null;
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Numeric

  private DomainMapping mapNumeric(SourceValueDomain domain, DomainKey key, String name, String description,
                                   List<Finding> findings) {
    String subject = key.subject();
    String datatype = domain.datatype();
    String numberType = numberType(datatype);
    if (numberType == null) {
      return DomainMapping.unsupported(key, name, "datatype-not-mapped",
          "Numeric datatype '" + datatype + "' has no agreed number type.", findings);
    }
    String min = domain.minimumValue();
    String max = domain.maximumValue();
    if (min == null && (CadsrConstants.NUMERIC_POSITIVE_INTEGER_LIST.contains(datatype)
        || CadsrConstants.NUMERIC_OCTET_LIST.contains(datatype))) {
      min = "0";
    }
    if (CadsrConstants.NUMERIC_BYTE_LIST.contains(datatype)) {
      min = min == null ? "-128" : min;
      max = max == null ? "127" : max;
    }
    if (CadsrConstants.NUMERIC_OCTET_LIST.contains(datatype)) {
      max = max == null ? "255" : max;
    }
    BigDecimal minValue;
    BigDecimal maxValue;
    try {
      minValue = bound(min, numberType, "minimum");
      maxValue = bound(max, numberType, "maximum");
    } catch (IllegalArgumentException e) {
      return DomainMapping.unsupported(key, name, "invalid-bound", reason(e), findings);
    }
    if (minValue != null && maxValue != null && minValue.compareTo(maxValue) > 0) {
      return DomainMapping.unsupported(key, name, "inconsistent-range",
          "Minimum value " + min + " exceeds maximum value " + max + ".", findings);
    }
    Integer decimalPlaces;
    try {
      decimalPlaces = nonNegativeInteger(domain.decimalPlace());
    } catch (IllegalArgumentException e) {
      return DomainMapping.unsupported(key, name, "invalid-precision", reason(e), findings);
    }
    if (decimalPlaces != null && INTEGER_TYPES.contains(numberType)) {
      if (decimalPlaces > 0) {
        findings.add(Finding.warning("decimal-places-ignored", subject,
            decimalPlaces + " decimal places on integer type " + numberType + " are not carried."));
      }
      decimalPlaces = null;
    }
    if (domain.minimumLength() != null || domain.maximumLength() != null) {
      findings.add(Finding.warning("length-not-enforced-for-number", subject,
          "Character lengths on a numeric domain are not enforced, as in the legacy importer."));
    }
    if (domain.displayFormat() != null) {
      findings.add(Finding.warning("display-format-not-enforced", subject,
          "Display format " + quote(domain.displayFormat()) + " is not enforced."));
    }
    ObjectNode rules = F.objectNode();
    rules.put("datatype", numberType);
    if (domain.unitOfMeasure() != null) {
      rules.put("unit", domain.unitOfMeasure());
    }
    if (minValue != null) {
      rules.put("minValue", minValue);
    }
    if (maxValue != null) {
      rules.put("maxValue", maxValue);
    }
    if (decimalPlaces != null) {
      rules.put("decimalPlaces", decimalPlaces);
    }
    return new DomainMapping(key, DomainMapping.Status.MAPPED, ConstraintKind.NUMERIC, name, description, rules,
        Canonical.ruleDigest(rules), List.of(), null, null, findings);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Temporal

  /**
   * Maps a domain whose datatype names one temporal type. Legacy definitions hold only that datatype. The display
   * format selects the granularity of a new field when it states components of the same temporal type, is reported
   * when it states coarser precision, and refuses the domain when it belongs to another temporal type. Lengths are
   * reported. Ranges, units and decimal places block binding unless the clock already expresses that precision.
   */
  private DomainMapping mapTemporal(SourceValueDomain domain, DomainKey key, String name, String description,
                                    String temporalType, List<Finding> findings) {
    String subject = key.subject();
    String datatype = domain.datatype();
    if (domain.minimumValue() != null || domain.maximumValue() != null) {
      return DomainMapping.unsupported(key, name, "temporal-range-unsupported",
          "Datatype '" + datatype + "' states a range from " + quote(String.valueOf(domain.minimumValue())) + " to "
              + quote(String.valueOf(domain.maximumValue())) + ". A temporal definition holds no range, and dropping "
              + "it would accept values the source forbids.", findings);
    }
    boolean wholeMinuteClock = TemporalFields.wholeMinuteClock(domain);
    if (!wholeMinuteClock && (domain.unitOfMeasure() != null || domain.decimalPlace() != null)) {
      return DomainMapping.unsupported(key, name, "temporal-quantity-unsupported",
          "Datatype '" + datatype + "' states a unit " + quote(String.valueOf(domain.unitOfMeasure()))
              + " or decimal places " + quote(String.valueOf(domain.decimalPlace())) + ", which describe a quantity "
              + "rather than a point in time.", findings);
    }
    String displayFormat = domain.displayFormat();
    String granularity = TemporalFields.fullPrecision(temporalType);
    String clock = TemporalFields.hasTime(temporalType) ? TemporalFields.CLOCK_24H : null;
    if (displayFormat != null) {
      TemporalFields.Format format = TemporalFields.format(displayFormat);
      if (format == null) {
        return DomainMapping.unsupported(key, name, "temporal-display-format-unrecognized",
            "Cannot infer the precision of " + temporalType + " from display format " + quote(displayFormat) + ".",
            findings);
      } else if (!format.temporalType().equals(temporalType)) {
        return DomainMapping.unsupported(key, name, "temporal-display-format-incompatible",
            "Display format " + quote(displayFormat) + " states " + format.temporalType() + " components, but "
                + "datatype '" + datatype + "' is " + temporalType + ". The format is not coerced.", findings);
      } else {
        granularity = format.granularity();
        if (format.clock() != null) {
          clock = format.clock();
        }
        if (TemporalFields.isReduced(temporalType, granularity)) {
          findings.add(Finding.warning("temporal-precision-reduced", subject,
              "Display format " + quote(displayFormat) + " states precision to the " + granularity + ". A new "
                  + "field shows granularity " + granularity + ", while the definition remains " + temporalType
                  + "."));
        }
      }
      findings.add(Finding.warning("display-format-not-enforced", subject,
          options.temporalRules() ? "The mask selects shared precision but is not enforced as a lexical format."
              : "Display format " + quote(displayFormat) + " is not enforced. It selects only the presentation of a new "
              + "field."));
    }
    if (domain.minimumLength() != null || domain.maximumLength() != null) {
      findings.add(Finding.warning("length-not-enforced-for-temporal", subject,
          "Character lengths " + quote(String.valueOf(domain.minimumLength())) + " to "
              + quote(String.valueOf(domain.maximumLength())) + " on a temporal domain are not enforced."));
    }
    ObjectNode rules = F.objectNode();
    rules.put("datatype", temporalType);
    ObjectNode ui = F.objectNode();
    if (options.temporalRules()) rules.put("granularity", granularity);
    else ui.put(TemporalFields.UI_GRANULARITY, granularity);
    if (clock != null) {
      ui.put(TemporalFields.UI_TIME_FORMAT, clock);
      (options.temporalRules() ? rules : ui).put(TemporalFields.UI_TIMEZONE, false);
    }
    ObjectNode source = F.objectNode();
    source.put("datatype", datatype);
    source.put("displayFormat", displayFormat);
    source.put("minimumLength", domain.minimumLength());
    source.put("maximumLength", domain.maximumLength());
    if (wholeMinuteClock) {
      source.put("decimalPlace", domain.decimalPlace());
      findings.add(Finding.info("temporal-whole-minute-clock", subject,
          "Four-digit HHMM uses the full width. Minute granularity excludes nonzero seconds and fractions, "
              + "preserving the source's zero decimal places."));
    }
    return new DomainMapping(key, DomainMapping.Status.MAPPED, ConstraintKind.TEMPORAL, name, description, rules,
        Canonical.ruleDigest(rules), List.of(), null, null, findings, ui, source);
  }

  /** The CEDAR number type for a recognized caDSR numeric datatype, or null. */
  static @Nullable String numberType(@Nullable String datatype) {
    if (CadsrConstants.NUMERIC_ANY_LIST.contains(datatype)) {
      return XSD_DECIMAL;
    }
    if (CadsrConstants.NUMERIC_INTEGER_LIST.contains(datatype)
        || CadsrConstants.NUMERIC_POSITIVE_INTEGER_LIST.contains(datatype)
        || CadsrConstants.NUMERIC_OCTET_LIST.contains(datatype)) {
      return XSD_INT;
    }
    if (CadsrConstants.NUMERIC_BYTE_LIST.contains(datatype)) {
      return XSD_BYTE;
    }
    if (CadsrConstants.NUMERIC_SHORT_INTEGER_LIST.contains(datatype)) {
      return XSD_SHORT;
    }
    if (CadsrConstants.NUMERIC_LONG_INTEGER_LIST.contains(datatype)) {
      return XSD_LONG;
    }
    if (BulkScalar.FLOATING_POINT.equals(datatype) || CadsrConstants.NUMERIC_FLOAT_LIST.contains(datatype)) {
      return XSD_FLOAT;
    }
    if (CadsrConstants.NUMERIC_DOUBLE_LIST.contains(datatype)) {
      return XSD_DOUBLE;
    }
    return null;
  }

  private static @Nullable BigDecimal bound(@Nullable String text, String numberType, String which) {
    if (text == null) {
      return null;
    }
    BigDecimal value;
    try {
      value = new BigDecimal(text.trim());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("The " + which + " value " + quote(text) + " is not a number.");
    }
    if (INTEGER_TYPES.contains(numberType)) {
      BigDecimal integral;
      try {
        integral = value.stripTrailingZeros();
        if (integral.scale() > 0) {
          throw new IllegalArgumentException("The " + which + " value " + text + " is not an integer, but the "
              + "number type is " + numberType + ".");
        }
        long asLong = integral.longValueExact();
        long low = switch (numberType) {
          case XSD_BYTE -> Byte.MIN_VALUE;
          case XSD_SHORT -> Short.MIN_VALUE;
          case XSD_INT -> Integer.MIN_VALUE;
          default -> Long.MIN_VALUE;
        };
        long high = switch (numberType) {
          case XSD_BYTE -> Byte.MAX_VALUE;
          case XSD_SHORT -> Short.MAX_VALUE;
          case XSD_INT -> Integer.MAX_VALUE;
          default -> Long.MAX_VALUE;
        };
        if (asLong < low || asLong > high) {
          throw new IllegalArgumentException("The " + which + " value " + text + " is outside the range of "
              + numberType + ".");
        }
        return BigDecimal.valueOf(asLong);
      } catch (ArithmeticException e) {
        throw new IllegalArgumentException("The " + which + " value " + text + " is outside the range of "
            + numberType + ".");
      }
    }
    return value;
  }

  private static @Nullable Integer nonNegativeInteger(@Nullable String text) {
    if (text == null) {
      return null;
    }
    try {
      int value = Integer.parseInt(text.trim());
      if (value < 0) {
        throw new IllegalArgumentException("The value " + text + " is negative.");
      }
      return value;
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("The value " + quote(text) + " is not a whole number.");
    }
  }

  /** The message of a rule rejected by {@link #bound} or {@link #nonNegativeInteger}, which always set one. */
  private static String reason(IllegalArgumentException e) {
    return Objects.requireNonNull(e.getMessage());
  }

  private static String quote(@Nullable String text) {
    return "'" + text + "'";
  }
}
