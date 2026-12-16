package org.metadatacenter.cadsr.ingestor.direct.source;

import java.util.List;

/**
 * One permissible value row of a caDSR value domain.
 *
 * @param code                  the submitted value ({@code VALIDVALUE}) exactly as exported, including leading zeros
 *                              and surrounding whitespace
 * @param meaning               the value meaning long name ({@code VALUEMEANING})
 * @param meaningDescription    the value meaning description
 * @param concepts              the raw concept code list ({@code MEANINGCONCEPTS}), such as {@code C25326,C12464}
 * @param conceptOrigin         the raw concept origin list ({@code MEANINGCONCEPTORIGIN})
 * @param beginDate             the permissible value begin date as exported
 * @param endDate               the permissible value end date as exported; a present value marks a retired code
 * @param valueMeaningId        the value meaning public ID ({@code VMPUBLICID})
 * @param valueMeaningVersion   the value meaning version ({@code VMVERSION})
 * @param alternateDefinitions  the alternate definitions of the value meaning, in source order
 * @param sourceOrder           the zero-based position of the row within its domain
 */
public record SourcePermissibleValue(
    String code,
    String meaning,
    String meaningDescription,
    String concepts,
    String conceptOrigin,
    String beginDate,
    String endDate,
    String valueMeaningId,
    String valueMeaningVersion,
    List<String> alternateDefinitions,
    int sourceOrder) {

  public SourcePermissibleValue {
    alternateDefinitions = alternateDefinitions == null ? List.of() : List.copyOf(alternateDefinitions);
  }

  public boolean isRetired() {
    return endDate != null;
  }
}
