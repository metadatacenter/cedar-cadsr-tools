package org.metadatacenter.cadsr.ingestor.direct.model;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Comparator;

/**
 * A reportable observation about the source, the CEDAR inventory or a planned action. Findings carry a stable
 * machine-readable code so that operators can count and filter them across runs.
 *
 * @param severity the effect on the run
 * @param code     a stable kebab-case reason, such as {@code ambiguous-code}
 * @param subject  what the finding concerns, such as {@code domain:2185793v1} or {@code cde:2001831v3}
 * @param detail   a human-readable explanation
 */
public record Finding(Severity severity, String code, String subject, String detail) {

  public enum Severity {
    /** Recorded for the reconciliation summary. Does not change any action. */
    INFO,
    /** A source semantic the mapping cannot carry, or a fact the operator should review. The action proceeds. */
    WARNING,
    /** The affected domain or CDE is not converted. Its existing CEDAR field, if any, is retained unchanged. */
    ERROR
  }

  public static final Comparator<Finding> ORDER = Comparator
      .comparing(Finding::subject)
      .thenComparing(Finding::code)
      .thenComparing(Finding::severity)
      .thenComparing(Finding::detail);

  public static Finding info(String code, String subject, String detail) {
    return new Finding(Severity.INFO, code, subject, detail);
  }

  public static Finding warning(String code, String subject, String detail) {
    return new Finding(Severity.WARNING, code, subject, detail);
  }

  public static Finding error(String code, String subject, String detail) {
    return new Finding(Severity.ERROR, code, subject, detail);
  }

  public ObjectNode toJson() {
    ObjectNode node = JsonNodeFactory.instance.objectNode();
    node.put("code", code);
    node.put("detail", detail);
    node.put("severity", severity.name());
    node.put("subject", subject);
    return node;
  }
}
