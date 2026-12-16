package org.metadatacenter.cadsr.ingestor.direct.source;

import java.util.List;

/**
 * A caDSR value domain as it appears inside one CDE record. Several CDEs can carry the same domain. The importer
 * identifies a domain by its public ID and source version, never by its labels.
 */
public record SourceValueDomain(
    String publicId,
    String version,
    String longName,
    String preferredName,
    String preferredDefinition,
    String workflowStatus,
    String contextName,
    String datatype,
    String valueDomainType,
    String unitOfMeasure,
    String displayFormat,
    String minimumLength,
    String maximumLength,
    String decimalPlace,
    String minimumValue,
    String maximumValue,
    List<SourcePermissibleValue> permissibleValues) {

  public SourceValueDomain {
    permissibleValues = permissibleValues == null ? List.of() : List.copyOf(permissibleValues);
  }
}
