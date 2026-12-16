package org.metadatacenter.cadsr.ingestor.direct.mapping;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Mapping choices that change what the importer publishes. All of them are recorded in the plan, so a plan digest
 * also identifies the options that produced it.
 *
 * @param codeNamespace       the IRI prefix under which answer identities are minted, as
 *                            {@code <namespace><domain public ID>/codes/<percent-encoded code>}. Choose it once;
 *                            changing it changes every answer identity
 * @param codeSourceAcronym   the {@code sourceAcronym} written on each explicit coded entry. It identifies a
 *                            CEDAR-local code list and must not name a terminology that CEDAR would look up
 * @param includeRetiredCodes whether permissible values with an end date stay members. The default keeps them,
 *                            which preserves the membership the legacy importer offered and the validity of
 *                            existing answers
 * @param allowWidening       whether an existing field may be rebound to rules that accept more than its current
 *                            rules. Off by default
 * @param largeListThreshold  the code count above which a domain is reported as a large list
 * @param separateCodeMeanings whether conflicting current meanings can be offered under distinct identities
 * @param durationText        whether new fields may use the reviewed quantity-and-unit text profile
 * @param duration whether to map the reviewed domain to native duration
 * @param nativeBoolean whether to plan reviewed Boolean domains offline
 * @param temporalRules whether temporal definitions own precision and zone permission
 */
public record ImportOptions(
    String codeNamespace,
    String codeSourceAcronym,
    boolean includeRetiredCodes,
    boolean allowWidening,
    int largeListThreshold,
    boolean separateCodeMeanings,
    boolean durationText,
    boolean duration,
    boolean temporalRules,
    boolean nativeBoolean) {

  public ImportOptions(String codeNamespace, String codeSourceAcronym, boolean includeRetiredCodes,
                       boolean allowWidening, int largeListThreshold, boolean separateCodeMeanings, boolean durationText,
                       boolean duration, boolean temporalRules) {
    this(codeNamespace, codeSourceAcronym, includeRetiredCodes, allowWidening, largeListThreshold,
        separateCodeMeanings, durationText, duration, temporalRules, false);
  }

  public ImportOptions(String codeNamespace, String codeSourceAcronym, boolean includeRetiredCodes,
                       boolean allowWidening, int largeListThreshold, boolean separateCodeMeanings, boolean durationText) {
    this(codeNamespace, codeSourceAcronym, includeRetiredCodes, allowWidening, largeListThreshold,
        separateCodeMeanings, durationText, false, false);
  }

  public ImportOptions(String codeNamespace, String codeSourceAcronym, boolean includeRetiredCodes,
                       boolean allowWidening, int largeListThreshold, boolean separateCodeMeanings) {
    this(codeNamespace, codeSourceAcronym, includeRetiredCodes, allowWidening, largeListThreshold, separateCodeMeanings,
        false);
  }

  public ImportOptions(String codeNamespace, String codeSourceAcronym, boolean includeRetiredCodes,
                       boolean allowWidening, int largeListThreshold) {
    this(codeNamespace, codeSourceAcronym, includeRetiredCodes, allowWidening, largeListThreshold, false);
  }

  public static final String DEFAULT_CODE_NAMESPACE = "https://repo.metadatacenter.org/cadsr/value-domains/";
  public static final String DEFAULT_CODE_SOURCE_ACRONYM = "LOCAL";

  public ImportOptions {
    if (duration && durationText) {
      throw new IllegalArgumentException("--duration and --duration-text are mutually exclusive");
    }
    if (codeNamespace == null || !(codeNamespace.startsWith("https://") || codeNamespace.startsWith("http://"))) {
      throw new IllegalArgumentException("The code namespace must be an absolute http(s) IRI: " + codeNamespace);
    }
    if (!codeNamespace.endsWith("/")) {
      codeNamespace = codeNamespace + "/";
    }
    if (codeSourceAcronym == null || codeSourceAcronym.isBlank()) {
      throw new IllegalArgumentException("The code source acronym must not be blank");
    }
    if (largeListThreshold < 1) {
      throw new IllegalArgumentException("The large list threshold must be positive");
    }
  }

  public static ImportOptions defaults() {
    return new ImportOptions(DEFAULT_CODE_NAMESPACE, DEFAULT_CODE_SOURCE_ACRONYM, true, false, 1000);
  }

  public ImportOptions withIncludeRetiredCodes(boolean value) {
    return new ImportOptions(codeNamespace, codeSourceAcronym, value, allowWidening, largeListThreshold,
        separateCodeMeanings, durationText, duration, temporalRules, nativeBoolean);
  }

  public ImportOptions withAllowWidening(boolean value) {
    return new ImportOptions(codeNamespace, codeSourceAcronym, includeRetiredCodes, value, largeListThreshold,
        separateCodeMeanings, durationText, duration, temporalRules, nativeBoolean);
  }

  public ImportOptions withLargeListThreshold(int value) {
    return new ImportOptions(codeNamespace, codeSourceAcronym, includeRetiredCodes, allowWidening, value,
        separateCodeMeanings, durationText, duration, temporalRules, nativeBoolean);
  }

  public ImportOptions withSeparateCodeMeanings(boolean value) {
    return new ImportOptions(codeNamespace, codeSourceAcronym, includeRetiredCodes, allowWidening, largeListThreshold,
        value, durationText, duration, temporalRules, nativeBoolean);
  }

  public ImportOptions withDurationText(boolean value) {
    return new ImportOptions(codeNamespace, codeSourceAcronym, includeRetiredCodes, allowWidening, largeListThreshold,
        separateCodeMeanings, value, duration, temporalRules, nativeBoolean);
  }

  public ImportOptions withDuration(boolean value) {
    return new ImportOptions(codeNamespace, codeSourceAcronym, includeRetiredCodes, allowWidening, largeListThreshold,
        separateCodeMeanings, durationText, value, temporalRules, nativeBoolean);
  }

  public ImportOptions withTemporalRules(boolean value) {
    return new ImportOptions(codeNamespace, codeSourceAcronym, includeRetiredCodes, allowWidening, largeListThreshold,
        separateCodeMeanings, durationText, duration, value, nativeBoolean);
  }

  public ImportOptions withNativeBoolean(boolean value) {
    return new ImportOptions(codeNamespace, codeSourceAcronym, includeRetiredCodes, allowWidening, largeListThreshold,
        separateCodeMeanings, durationText, duration, temporalRules, value);
  }

  public ObjectNode toJson() {
    ObjectNode node = JsonNodeFactory.instance.objectNode();
    node.put("allowWidening", allowWidening);
    node.put("codeNamespace", codeNamespace);
    node.put("codeSourceAcronym", codeSourceAcronym);
    node.put("includeRetiredCodes", includeRetiredCodes);
    node.put("largeListThreshold", largeListThreshold);
    // Preserve the serialized options and digests of existing plans in strict mode.
    if (separateCodeMeanings) node.put("separateCodeMeanings", true);
    if (durationText) node.put("durationText", true);
    if (duration) node.put("duration", true);
    if (temporalRules) node.put("temporalRules", true);
    if (nativeBoolean) node.put("nativeBoolean", true);
    return node;
  }
}
