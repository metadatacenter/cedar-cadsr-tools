package org.metadatacenter.cadsr.ingestor.direct.mapping;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.source.SourceValueDomain;

import java.util.List;

/** Exact scalar names in bulk XML. Never infer a type from a CDE title, a display mask or a unit. */
final class BulkScalar {
  static final String SAS_CHAR = "SAS Char";
  static final String FLOATING_POINT = "Floating-point";

  private BulkScalar() {
  }

  static boolean matches(@Nullable String datatype) {
    return SAS_CHAR.equals(datatype) || FLOATING_POINT.equals(datatype);
  }

  static @Nullable DomainMapping check(SourceValueDomain domain, DomainKey key, String name, List<Finding> findings) {
    if (!domain.permissibleValues().isEmpty()) {
      return DomainMapping.unsupported(key, name, "scalar-permissible-values",
          "A non-enumerated " + domain.datatype() + " domain also lists permissible values. Review the source "
              + "before using a scalar constraint.", findings);
    }
    if (SAS_CHAR.equals(domain.datatype())) {
      if (domain.minimumValue() != null || domain.maximumValue() != null || domain.decimalPlace() != null
          || domain.unitOfMeasure() != null) {
        return DomainMapping.unsupported(key, name, "string-quantity-unsupported",
            "SAS Char has a numeric bound, precision or unit that a string constraint cannot enforce.", findings);
      }
    } else {
      // Every numeric literal already has at least one character. Other lexical limits need a separate rule.
      String min = domain.minimumLength();
      if (domain.maximumLength() != null || (min != null && !"0".equals(min) && !"1".equals(min))) {
        return withSource(DomainMapping.unsupported(key, name, "numeric-length-unsupported",
            "A numeric constraint cannot enforce the specified character lengths on Floating-point.", findings),
            domain);
      }
    }
    return null;
  }

  /** Preserve source facets separately from the normalized CEDAR rules and their digest. */
  static DomainMapping withSource(DomainMapping mapped, SourceValueDomain domain) {
    ObjectNode source = JsonNodeFactory.instance.objectNode();
    source.put("datatype", domain.datatype());
    source.put("minimumLength", domain.minimumLength());
    source.put("maximumLength", domain.maximumLength());
    source.put("minimumValue", domain.minimumValue());
    source.put("maximumValue", domain.maximumValue());
    source.put("decimalPlace", domain.decimalPlace());
    source.put("unitOfMeasure", domain.unitOfMeasure());
    source.put("displayFormat", domain.displayFormat());
    return new DomainMapping(mapped.key(), mapped.status(), mapped.kind(), mapped.name(), mapped.description(),
        mapped.rules(), mapped.ruleDigest(), mapped.entries(), mapped.reasonCode(), mapped.reasonDetail(),
        mapped.findings(), mapped.fieldUi(), source);
  }
}
