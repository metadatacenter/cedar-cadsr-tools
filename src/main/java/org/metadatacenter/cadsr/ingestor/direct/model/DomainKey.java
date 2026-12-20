package org.metadatacenter.cadsr.ingestor.direct.model;

import java.util.Comparator;

/**
 * The reuse key of a caDSR value domain: its public ID and its source version. Labels never participate.
 */
public record DomainKey(String publicId, String version) implements Comparable<DomainKey> {

  private static final Comparator<DomainKey> ORDER = Comparator
      .comparing(DomainKey::publicId, Versions::compareNumericAware)
      .thenComparing(DomainKey::version, Versions::compareNumericAware);

  public DomainKey {
    if (publicId == null || publicId.isBlank() || version == null || version.isBlank()) {
      throw new IllegalArgumentException("A value domain key needs a public ID and a version");
    }
  }

  /** A compact stable rendering, such as {@code 2185793v1}, used in ledgers, reports and definition names. */
  public String asString() {
    return publicId + "v" + version;
  }

  public String subject() {
    return "domain:" + asString();
  }

  @Override
  public int compareTo(DomainKey other) {
    return ORDER.compare(this, other);
  }

  @Override
  public String toString() {
    return asString();
  }
}
