package org.metadatacenter.cadsr.ingestor.direct.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.cde.CadsrConstants;
import org.metadatacenter.cadsr.ingestor.direct.model.ConstraintKind;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;
import org.metadatacenter.cadsr.ingestor.direct.source.SourceValueDomain;

import java.util.List;
import java.util.Map;

/**
 * The field-local presentation of a temporal field and the classification of caDSR display formats that feeds it.
 *
 * <p>Legacy definitions leave precision and zone in the UI. Shared rules project both onto the field.
 * The clock remains local in both profiles.
 *
 * <p>Display formats are classified by exact spelling. An unknown format prevents automatic binding because the
 * precision of the source is uncertain. No format is parsed or enforced as a rule.
 */
public final class TemporalFields {

  public static final String XSD_DATE = "xsd:date";
  public static final String XSD_TIME = "xsd:time";
  public static final String XSD_DATETIME = "xsd:dateTime";

  public static final String INPUT_TYPE = "temporal";
  public static final String UI = "_ui";
  public static final String UI_INPUT_TYPE = "inputType";
  public static final String UI_GRANULARITY = "temporalGranularity";
  public static final String UI_TIME_FORMAT = "inputTimeFormat";
  public static final String UI_TIMEZONE = "timezoneEnabled";
  public static final String TEMPORAL_TYPE = "temporalType";

  public static final String YEAR = "year";
  public static final String MONTH = "month";
  public static final String DAY = "day";
  public static final String HOUR = "hour";
  public static final String MINUTE = "minute";
  public static final String SECOND = "second";
  public static final String DECIMAL_SECOND = "decimalSecond";
  public static final String CLOCK_24H = "24h";
  private static final String MILITARY_MINUTES = "TIME (HR(24):MN)";

  /** The granularities a field of each temporal type can show, from coarsest to finest. */
  private static final Map<String, List<String>> GRANULARITIES = Map.of(
      XSD_DATE, List.of(YEAR, MONTH, DAY),
      XSD_TIME, List.of(HOUR, MINUTE, SECOND, DECIMAL_SECOND),
      XSD_DATETIME, List.of(DAY, HOUR, MINUTE, SECOND, DECIMAL_SECOND));

  /** The granularity at which each temporal type carries a complete value. */
  private static final Map<String, String> FULL_PRECISION = Map.of(
      XSD_DATE, DAY, XSD_TIME, SECOND, XSD_DATETIME, SECOND);

  /**
   * What a recognized display format states: the temporal type its components belong to, the finest component it
   * shows and, when it names one, the clock.
   */
  public record Format(String temporalType, String granularity, @Nullable String clock) {
  }

  private static final Map<String, Format> FORMATS = Map.ofEntries(
      Map.entry("YYYY", new Format(XSD_DATE, YEAR, null)),
      Map.entry("MM/YYYY", new Format(XSD_DATE, MONTH, null)),
      Map.entry("MMYYYY", new Format(XSD_DATE, MONTH, null)),
      Map.entry("YYYYMM", new Format(XSD_DATE, MONTH, null)),
      Map.entry("DD/MON/YYYY", new Format(XSD_DATE, DAY, null)),
      Map.entry("YYYYMMDD", new Format(XSD_DATE, DAY, null)),
      Map.entry("DD-MON-YYYY", new Format(XSD_DATE, DAY, null)),
      Map.entry("DY/MTH/YR", new Format(XSD_DATE, DAY, null)),
      Map.entry("MM/DD/YYYY", new Format(XSD_DATE, DAY, null)),
      Map.entry("MMDDYYYY", new Format(XSD_DATE, DAY, null)),
      Map.entry("MON/DD/YYYY", new Format(XSD_DATE, DAY, null)),
      Map.entry("YYYY-MM-DD", new Format(XSD_DATE, DAY, null)),
      Map.entry("mm/dd/yyyy", new Format(XSD_DATE, DAY, null)),
      Map.entry("mm/dd/yy", new Format(XSD_DATE, DAY, null)),
      Map.entry("hh", new Format(XSD_TIME, HOUR, null)),
      Map.entry(MILITARY_MINUTES, new Format(XSD_TIME, MINUTE, CLOCK_24H)),
      Map.entry("TIME_HH:MM", new Format(XSD_TIME, MINUTE, null)),
      Map.entry("TIME_MIN", new Format(XSD_TIME, MINUTE, null)),
      Map.entry("hh:mm", new Format(XSD_TIME, MINUTE, null)),
      Map.entry("hhmm", new Format(XSD_TIME, MINUTE, null)),
      Map.entry("hh:mm:ss", new Format(XSD_TIME, SECOND, null)),
      Map.entry("hhmmss", new Format(XSD_TIME, SECOND, null)));

  private TemporalFields() {
  }

  /** Four digits HHMM account for the entire source width. Zero decimal places adds no finer precision. */
  static boolean wholeMinuteClock(SourceValueDomain domain) {
    return CadsrConstants.TIME.equals(domain.datatype()) && MILITARY_MINUTES.equals(domain.displayFormat())
        && "4".equals(domain.minimumLength()) && "4".equals(domain.maximumLength())
        && "0".equals(domain.decimalPlace()) && domain.unitOfMeasure() == null
        && domain.minimumValue() == null && domain.maximumValue() == null && domain.permissibleValues().isEmpty();
  }

  /** Detect conflicting copies before using either profile. Never coerce absent zones to false. */
  public static @Nullable String profileProblem(JsonNode field, DomainMapping mapping) {
    JsonNode rules = field.path("_valueConstraints");
    JsonNode ui = field.path(UI);
    for (String key : List.of(UI_GRANULARITY, UI_TIMEZONE)) {
      if (rules.has(key) && ui.has(key) && !rules.path(key).equals(ui.path(key))) {
        return "Conflicting _valueConstraints." + key + " and _ui." + key + ".";
      }
    }
    if (mapping.mappedRules().has("granularity")) {
      if (!mapping.mappedRules().path("granularity").equals(rules.path(UI_GRANULARITY))
          || !mapping.mappedRules().path(UI_TIMEZONE).equals(rules.path(UI_TIMEZONE))
          || (ui.has(UI_TIMEZONE) && !rules.has(UI_TIMEZONE))) {
        return "Existing precision or zone policy requires review before sharing rules.";
      }
    } else if (rules.has(UI_GRANULARITY) || rules.has(UI_TIMEZONE)) {
      return "A datatype-only definition cannot replace shared temporal rules.";
    }
    return null;
  }

  public static JsonNode effective(JsonNode field, String key) {
    JsonNode rules = field.path("_valueConstraints");
    return rules.has(key) ? rules.path(key) : field.path(UI).path(key);
  }

  public static @Nullable String durationProblem(JsonNode body, DomainMapping mapping) {
    JsonNode ui = body.path(UI);
    boolean duration = "duration".equals(ui.path(UI_INPUT_TYPE).asText());
    if (mapping.kind() == ConstraintKind.DURATION) {
      if (!duration || ui.has(UI_TIME_FORMAT) || ui.has(UI_TIMEZONE) || ui.has(UI_GRANULARITY)) {
        return "Expected a duration field without clock or temporal settings.";
      }
    } else if (duration || body.path("_valueConstraints").has("durationType")) {
      return "A duration field cannot change answer family.";
    }
    return null;
  }

  /** The field enforces the source's whole-minute precision, so an incompatible local setting cannot be kept. */
  public static @Nullable String clockProblem(JsonNode field, DomainMapping mapping) {
    JsonNode source = mapping.source();
    if (source == null || !MILITARY_MINUTES.equals(source.path("displayFormat").asText())
        || !"0".equals(source.path("decimalPlace").asText())) return null;
    JsonNode ui = field.path(UI);
    if (MINUTE.equals(effective(field, UI_GRANULARITY).asText()) && CLOCK_24H.equals(ui.path(UI_TIME_FORMAT).asText())
        && effective(field, UI_TIMEZONE).isBoolean() && !effective(field, UI_TIMEZONE).booleanValue()) return null;
    return "The source requires a 24-hour clock with whole minutes and no time zone.";
  }

  /** The recognized display format with this exact spelling, or null. */
  public static @Nullable Format format(@Nullable String displayFormat) {
    return displayFormat == null ? null : FORMATS.get(displayFormat);
  }

  /** The granularity at which a value of this temporal type is complete, or null for an unknown temporal type. */
  public static @Nullable String fullPrecision(String temporalType) {
    return FULL_PRECISION.get(temporalType);
  }

  /** Whether a field of this temporal type can show this granularity. */
  public static boolean allowsGranularity(String temporalType, String granularity) {
    List<String> allowed = GRANULARITIES.get(temporalType);
    return allowed != null && allowed.contains(granularity);
  }

  /** Whether the granularity is coarser than the complete value of the temporal type. */
  public static boolean isReduced(String temporalType, String granularity) {
    List<String> allowed = GRANULARITIES.get(temporalType);
    return allowed != null && allowed.indexOf(granularity) >= 0
        && allowed.indexOf(granularity) < allowed.indexOf(FULL_PRECISION.get(temporalType));
  }

  /** Whether the temporal type has a time of day, and so a clock and a time-zone switch. */
  public static boolean hasTime(String temporalType) {
    return XSD_TIME.equals(temporalType) || XSD_DATETIME.equals(temporalType);
  }

  /**
   * Whether a stored field presents temporal answers: its input type is {@code temporal}, or it declares no input
   * type and carries a temporal type.
   */
  public static boolean isTemporalField(JsonNode field) {
    JsonNode inputType = field.path(UI).path(UI_INPUT_TYPE);
    if (inputType.isTextual()) {
      return INPUT_TYPE.equals(inputType.asText());
    }
    return field.path("_valueConstraints").hasNonNull(TEMPORAL_TYPE);
  }

  /**
   * Whether a stored field shows any sign of temporal answers, so that rebinding it to another family would change
   * its answers: a temporal input type or a temporal type in its rules.
   */
  public static boolean hasTemporalTrait(JsonNode field) {
    return INPUT_TYPE.equals(field.path(UI).path(UI_INPUT_TYPE).asText(null))
        || field.path("_valueConstraints").hasNonNull(TEMPORAL_TYPE);
  }
}
