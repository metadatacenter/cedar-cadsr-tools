package org.metadatacenter.cadsr.ingestor.direct.model;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * One permissible value of a coded definition and its crosswalk. The definition carries the IRI and label. The
 * crosswalk keeps every source detail the definition cannot carry, so that the import can be reproduced and existing
 * answers can be traced.
 *
 * @param code                 the exact submitted code
 * @param iri                  the CEDAR-owned identity for a domain and code, qualified by meaning when separated
 * @param label                the display meaning offered to respondents
 * @param meaningDescription   the value meaning description
 * @param valueMeaningId       the value meaning public ID
 * @param valueMeaningVersion  the value meaning version
 * @param concepts             the concept codes in source order; empty when the value has no concept mapping
 * @param conceptsRaw          the concept list exactly as exported, including its separators
 * @param conceptOrigin        the concept origin exactly as exported
 * @param beginDate            the permissible value begin date as exported
 * @param endDate              the permissible value end date as exported, or null
 * @param alternateDefinitions the alternate definitions merged from duplicate rows of the same value meaning
 * @param legacyValueIds       the identifiers the legacy ontology importer derived for the rows with this code;
 *                             existing answers may carry them. Empty when they cannot be computed. Duplicate rows
 *                             that differ in any legacy-hashed detail produce more than one identifier
 * @param sourceOrder          the first contributing row (first current row for a resolved collision)
 * @param member               whether the code belongs to the published definition. A retired code is kept in the
 *                             crosswalk but is not a member when the import excludes retired codes
 */
public record CodedEntry(
    String code,
    String iri,
    String label,
    @Nullable String meaningDescription,
    @Nullable String valueMeaningId,
    @Nullable String valueMeaningVersion,
    List<String> concepts,
    @Nullable String conceptsRaw,
    @Nullable String conceptOrigin,
    @Nullable String beginDate,
    @Nullable String endDate,
    List<String> alternateDefinitions,
    List<String> legacyValueIds,
    int sourceOrder,
    boolean member) {

  public CodedEntry {
    concepts = List.copyOf(concepts);
    alternateDefinitions = List.copyOf(alternateDefinitions);
    legacyValueIds = List.copyOf(legacyValueIds);
  }

  public boolean retired() {
    return endDate != null;
  }

  public ObjectNode toCrosswalkJson() {
    JsonNodeFactory f = JsonNodeFactory.instance;
    ObjectNode node = f.objectNode();
    ArrayNode alternates = node.putArray("alternateDefinitions");
    alternateDefinitions.forEach(alternates::add);
    node.put("beginDate", beginDate);
    node.put("code", code);
    ArrayNode conceptArray = node.putArray("concepts");
    concepts.forEach(conceptArray::add);
    node.put("conceptOrigin", conceptOrigin);
    node.put("conceptsRaw", conceptsRaw);
    node.put("endDate", endDate);
    node.put("iri", iri);
    node.put("label", label);
    ArrayNode legacy = node.putArray("legacyValueIds");
    legacyValueIds.forEach(legacy::add);
    node.put("meaningDescription", meaningDescription);
    node.put("member", member);
    node.put("retired", retired());
    node.put("sourceOrder", sourceOrder);
    node.put("valueMeaningId", valueMeaningId);
    node.put("valueMeaningVersion", valueMeaningVersion);
    return node;
  }
}
