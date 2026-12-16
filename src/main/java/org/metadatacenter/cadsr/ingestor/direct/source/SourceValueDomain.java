package org.metadatacenter.cadsr.ingestor.direct.source;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A caDSR value domain as it appears inside one CDE record. Several CDEs can carry the same domain. The importer
 * identifies a domain by its public ID and source version, never by its labels.
 */
public record SourceValueDomain(
    @Nullable String publicId,
    @Nullable String version,
    @Nullable String longName,
    @Nullable String preferredName,
    @Nullable String preferredDefinition,
    @Nullable String workflowStatus,
    @Nullable String contextName,
    @Nullable String datatype,
    @Nullable String valueDomainType,
    @Nullable String unitOfMeasure,
    @Nullable String displayFormat,
    @Nullable String minimumLength,
    @Nullable String maximumLength,
    @Nullable String decimalPlace,
    @Nullable String minimumValue,
    @Nullable String maximumValue,
    List<SourcePermissibleValue> permissibleValues,
    @Nullable String booleanReviewProblem) {

  public SourceValueDomain(@Nullable String publicId, @Nullable String version, @Nullable String longName,
      @Nullable String preferredName, @Nullable String preferredDefinition, @Nullable String workflowStatus,
      @Nullable String contextName, @Nullable String datatype, @Nullable String valueDomainType,
      @Nullable String unitOfMeasure, @Nullable String displayFormat, @Nullable String minimumLength,
      @Nullable String maximumLength, @Nullable String decimalPlace, @Nullable String minimumValue,
      @Nullable String maximumValue, List<SourcePermissibleValue> permissibleValues) {
    this(publicId, version, longName, preferredName, preferredDefinition, workflowStatus, contextName, datatype,
        valueDomainType, unitOfMeasure, displayFormat, minimumLength, maximumLength, decimalPlace, minimumValue,
        maximumValue, permissibleValues, "Original XML restrictions unavailable");
  }

  public SourceValueDomain {
    permissibleValues = permissibleValues == null ? List.of() : List.copyOf(permissibleValues);
  }
}
