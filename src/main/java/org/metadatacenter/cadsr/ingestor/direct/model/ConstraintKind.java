package org.metadatacenter.cadsr.ingestor.direct.model;

import org.jspecify.annotations.Nullable;

import java.util.Set;

/**
 * The value-constraint families this importer can publish, with the CEDAR field type that binds to each.
 */
public enum ConstraintKind {
  /** An explicit list of caDSR permissible values, published with datatype {@code iri}. */
  CODED("iri", "controlled-term-field", "@id"),
  /** Length rules on a string, published with datatype {@code xsd:string}. */
  STRING("xsd:string", "text-field", "@value"),
  /** Numeric type, bounds, precision and unit. The datatype is one of the existing numeric datatypes. */
  NUMERIC(null, "numeric-field", "@value"),
  BOOLEAN("xsd:boolean", "boolean-field", "@value"),
  /** Calendar and elapsed components in a single literal. */
  DURATION("xsd:duration", "duration-field", "@value"),
  /** A date, time or timestamp with legacy or shared precision and zone policy. */
  TEMPORAL(null, "temporal-field", "@value");

  /** The datatypes of a temporal definition, spelled exactly as CEDAR spells them. */
  public static final Set<String> TEMPORAL_DATATYPES = Set.of("xsd:date", "xsd:time", "xsd:dateTime");

  private final @Nullable String fixedDatatype;
  private final String fieldType;
  private final String instanceKey;

  ConstraintKind(@Nullable String fixedDatatype, String fieldType, String instanceKey) {
    this.fixedDatatype = fixedDatatype;
    this.fieldType = fieldType;
    this.instanceKey = instanceKey;
  }

  /** The datatype of every definition of this kind, or null when it varies, as for numbers and temporal values. */
  public @Nullable String fixedDatatype() {
    return fixedDatatype;
  }

  /** The YAML type of a field that binds to a definition of this kind. */
  public String fieldType() {
    return fieldType;
  }

  /**
   * The instance property a compatible existing field declares: {@code @id} for coded answers and {@code @value}
   * for literal answers. An existing field with the other shape cannot be rebound without changing stored answers.
   */
  public String instanceKey() {
    return instanceKey;
  }
}
