package org.metadatacenter.cadsr.ingestor.direct.source;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * One caDSR CDE record read from a local export.
 *
 * @param publicId             the CDE public ID
 * @param version              the CDE source version as exported, such as {@code 3} or {@code 2.31}
 * @param longName             the CDE long name
 * @param preferredName        the CDE preferred name
 * @param preferredDefinition  the CDE definition
 * @param workflowStatus       the CDE workflow status, such as {@code RELEASED}
 * @param contextName          the owning caDSR context
 * @param preferredQuestion    the preferred question text from the reference documents, or null
 * @param alternateQuestions   the alternate question texts in source order
 * @param categoryIds          the caDSR category identifiers derived from the classification list, as the legacy
 *                             category ingestion computes them
 * @param valueDomain          the value domain the CDE uses
 * @param sourceRef            the file and record position, for reports only
 */
public record SourceCde(
    String publicId,
    String version,
    @Nullable String longName,
    @Nullable String preferredName,
    @Nullable String preferredDefinition,
    @Nullable String workflowStatus,
    @Nullable String contextName,
    @Nullable String preferredQuestion,
    List<String> alternateQuestions,
    List<String> categoryIds,
    @Nullable SourceValueDomain valueDomain,
    String sourceRef) {

  public SourceCde {
    alternateQuestions = alternateQuestions == null ? List.of() : List.copyOf(alternateQuestions);
    categoryIds = categoryIds == null ? List.of() : List.copyOf(categoryIds);
  }
}
