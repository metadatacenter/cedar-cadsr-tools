package org.metadatacenter.cadsr.ingestor.direct.mapping;

import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.direct.source.SourcePermissibleValue;
import org.metadatacenter.cadsr.ingestor.direct.source.SourceValueDomain;
import org.metadatacenter.constant.OntologyAndValueSetConstants;

import java.util.Map;

/**
 * Recomputes the value identifier the legacy ontology importer derived for a permissible value, so that the
 * crosswalk can trace answers recorded under the legacy path. The legacy identifier is the lowercase SHA-1 of the
 * value set identifier followed by the text rendering of the legacy {@code Value} object, which includes the label,
 * description and dates. That is why a relabeled value received a new legacy identifier.
 *
 * <p>This class only reproduces a string computation. It reads no ontology, loads no OWL library and calls no
 * service. The result is computed from trimmed source values, so it can differ from the stored identifier when an
 * export pads a field with whitespace. Reconciliation reports such differences rather than relying on them.
 */
public final class LegacyAnswerIds {

  private static final String NCIT_IRI = "http://ncicb.nci.nih.gov/xml/owl/EVS/Thesaurus.owl#";
  private static final String CTCAE_IRI = "http://ncicb.nci.nih.gov/xml/owl/EVS/ctcae5.owl#";
  private static final Map<String, String> ORIGIN_IRI = Map.of(
      "NCI Thesaurus", NCIT_IRI,
      "NCI Thesaurus,NCI Thesaurus", NCIT_IRI,
      "NCI Thesaurus,NCI Thesaurus,NCI Thesaurus", NCIT_IRI,
      "NCI Thesaurus,NCI Thesaurus,NCI Thesaurus,NCI Thesaurus", NCIT_IRI,
      "CTCAE", CTCAE_IRI);
  private static final Map<String, String> ORIGIN_LABEL = Map.of(
      "NCI Thesaurus", "NCIT",
      "NCI Thesaurus,NCI Thesaurus", "NCIT",
      "NCI Thesaurus,NCI Thesaurus,NCI Thesaurus", "NCIT",
      "NCI Thesaurus,NCI Thesaurus,NCI Thesaurus,NCI Thesaurus", "NCIT",
      "CTCAE", "CTCAE");

  private LegacyAnswerIds() {
  }

  /** The legacy identifier, or null when the legacy importer would have failed on this value. */
  public static @Nullable String legacyValueId(SourceValueDomain domain, SourcePermissibleValue value) {
    if (domain.publicId() == null) {
      return null;
    }
    String valueSetId = "VD" + domain.publicId() + (domain.version() == null ? "" : "v" + domain.version());
    String termIri;
    String concepts = value.concepts();
    if (concepts == null) {
      termIri = OntologyAndValueSetConstants.CADSR_VALUE_SETS_ONTOLOGY_IRI + "VM" + value.valueMeaningId() + "v"
          + value.valueMeaningVersion();
    } else {
      String ontologyIri = ORIGIN_IRI.get(value.conceptOrigin() == null ? "" : value.conceptOrigin());
      if (concepts.contains(",") || concepts.contains(":")) {
        int colon = concepts.indexOf(':');
        int comma = concepts.indexOf(',');
        int first = colon == -1 ? comma : comma == -1 ? colon : Math.min(colon, comma);
        termIri = ontologyIri + concepts.substring(0, first);
      } else {
        termIri = ontologyIri + concepts;
      }
    }
    String termSource = ORIGIN_LABEL.get(value.conceptOrigin() == null ? "" : value.conceptOrigin());
    String code = value.code() == null || value.code().isEmpty() ? null : value.code();
    String rendering = "Value{id=" + value.valueMeaningId()
        + ", version=" + value.valueMeaningVersion()
        + ", dbLabel=" + code
        + ", displayLabel=" + value.meaning()
        + ", termIri=" + termIri
        + ", termSource=" + termSource
        + ", description=" + value.meaningDescription()
        + ", beginDate=" + value.beginDate()
        + ", endDate=" + value.endDate()
        + "}";
    return Canonical.sha1(valueSetId + rendering);
  }
}
