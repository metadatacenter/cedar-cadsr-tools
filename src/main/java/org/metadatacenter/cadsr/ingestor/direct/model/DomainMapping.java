package org.metadatacenter.cadsr.ingestor.direct.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.direct.mapping.Canonical;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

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
 * @param source       the source details the definition does not carry, kept for the plan report; includes temporal metadata
 *                     or the per-row evidence for code collisions when present
 */
public record DomainMapping(
    DomainKey key,
    Status status,
    @Nullable ConstraintKind kind,
    String name,
    @Nullable String description,
    @Nullable ObjectNode rules,
    @Nullable String ruleDigest,
    List<CodedEntry> entries,
    @Nullable String reasonCode,
    @Nullable String reasonDetail,
    List<Finding> findings,
    @Nullable ObjectNode fieldUi,
    @Nullable ObjectNode source) {

  public enum Status { MAPPED, UNSUPPORTED }

  public DomainMapping {
    entries = entries == null ? List.of() : List.copyOf(entries);
    findings = findings == null ? List.of() : List.copyOf(findings);
  }

  /** A mapping without field presentation or extra source details, as for coded, string and numeric domains. */
  public DomainMapping(DomainKey key, Status status, @Nullable ConstraintKind kind, String name,
                       @Nullable String description, @Nullable ObjectNode rules, @Nullable String ruleDigest,
                       List<CodedEntry> entries, @Nullable String reasonCode, @Nullable String reasonDetail,
                       List<Finding> findings) {
    this(key, status, kind, name, description, rules, ruleDigest, entries, reasonCode, reasonDetail, findings, null,
        null);
  }

  /** A code has more than one source meaning, even when it has a single usable display today. */
  public boolean hasCodeCollisions() {
    return source != null && source.has("codeCollisions");
  }

  // A projected value list cannot distinguish an unambiguous code from a reused code with the same label.
  // Ignore XML ordering, but refuse to pick one record when the histories disagree for a single domain revision.
  public @Nullable String collisionDigest() {
    if (source == null || !source.has("codeCollisions")) return null;
    List<String> rows = new ArrayList<>();
    for (JsonNode collision : source.path("codeCollisions")) {
      for (JsonNode row : collision.path("rows")) {
        ObjectNode copy = row.deepCopy();
        copy.remove("sourceOrder");
        copy.set("code", collision.path("code"));
        rows.add(Canonical.text(copy));
      }
    }
    rows.sort(Comparator.naturalOrder());
    return Canonical.sha256(String.join("\n", rows));
  }

  /** Accessors for operations that require a successfully mapped domain. */
  public ConstraintKind mappedKind() {
    return Objects.requireNonNull(kind, "No kind on an unsupported domain");
  }

  public String mappedDigest() {
    return Objects.requireNonNull(ruleDigest, "No digest on an unsupported domain");
  }

  public ObjectNode mappedRules() {
    return Objects.requireNonNull(rules, "No rules on an unsupported domain");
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
