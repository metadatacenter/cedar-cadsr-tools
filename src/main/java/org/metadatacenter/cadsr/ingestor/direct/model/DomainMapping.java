package org.metadatacenter.cadsr.ingestor.direct.model;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/**
 * The result of mapping one value domain record. A mapped domain carries the standalone definition body and its
 * canonical rule digest. An unsupported domain carries the reason, and no CEDAR artifact is created for it.
 *
 * @param key          the domain reuse key
 * @param status       whether the domain can be published
 * @param kind         the definition family, or null when unsupported
 * @param name         the definition name
 * @param description  the definition description
 * @param rules        the {@code _valueConstraints} body: {@code datatype} plus the rule keys, values in source order
 * @param ruleDigest   the canonical digest of the rules, independent of value order and number spelling
 * @param entries      the coded entries with their crosswalk details; empty for other definitions
 * @param reasonCode   the stable reason an unsupported domain was refused, or null
 * @param reasonDetail an explanation of the refusal, or null
 * @param findings     warnings and information produced while mapping
 * @param fieldUi      the {@code _ui} keys a new field of this domain receives, derived from the source display
 *                     format; null except for temporal definitions. Never part of the rules or their digest
 * @param source       the source details the definition does not carry, kept for the plan report; null except
 *                     for temporal definitions
 */
public record DomainMapping(
    DomainKey key,
    Status status,
    ConstraintKind kind,
    String name,
    String description,
    ObjectNode rules,
    String ruleDigest,
    List<CodedEntry> entries,
    String reasonCode,
    String reasonDetail,
    List<Finding> findings,
    ObjectNode fieldUi,
    ObjectNode source) {

  public enum Status { MAPPED, UNSUPPORTED }

  public DomainMapping {
    entries = entries == null ? List.of() : List.copyOf(entries);
    findings = findings == null ? List.of() : List.copyOf(findings);
  }

  /** A mapping without field presentation or extra source details, as for coded, string and numeric domains. */
  public DomainMapping(DomainKey key, Status status, ConstraintKind kind, String name, String description,
                       ObjectNode rules, String ruleDigest, List<CodedEntry> entries, String reasonCode,
                       String reasonDetail, List<Finding> findings) {
    this(key, status, kind, name, description, rules, ruleDigest, entries, reasonCode, reasonDetail, findings, null,
        null);
  }

  public boolean isMapped() {
    return status == Status.MAPPED;
  }

  public static DomainMapping unsupported(DomainKey key, String name, String reasonCode, String reasonDetail,
                                          List<Finding> findings) {
    return new DomainMapping(key, Status.UNSUPPORTED, null, name, null, null, null, List.of(), reasonCode,
        reasonDetail, findings);
  }
}
