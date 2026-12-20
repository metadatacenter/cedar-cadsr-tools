package org.metadatacenter.cadsr.ingestor.direct.model;

/**
 * Version arithmetic for source and CEDAR versions. caDSR versions have one or two numeric parts, such as {@code 3}
 * or {@code 2.31}. CEDAR versions have three, such as {@code 1.2.2}.
 */
public final class Versions {

  private Versions() {
  }

  /**
   * The CEDAR version the legacy importer derived from a caDSR version by padding it to three parts, such as
   * {@code 3.0.0} for {@code 3}. Generated CDE fields carry this value in {@code pav:version}.
   */
  public static String cdeFieldVersion(String sourceVersion) {
    String[] parts = sourceVersion.trim().split("\\.");
    String[] padded = {"0", "0", "0"};
    System.arraycopy(parts, 0, padded, 0, Math.min(parts.length, 3));
    return String.join(".", padded);
  }

  /** The next patch version, such as {@code 3.0.1} for {@code 3.0.0}. */
  public static String nextPatch(String cedarVersion) {
    int[] parts = parse(cedarVersion);
    return parts[0] + "." + parts[1] + "." + (parts[2] + 1);
  }

  /** The next minor version, such as {@code 1.1.0} for {@code 1.0.3}. */
  public static String nextMinor(String cedarVersion) {
    int[] parts = parse(cedarVersion);
    return parts[0] + "." + (parts[1] + 1) + ".0";
  }

  public static int compareCedar(String a, String b) {
    int[] x = parse(a);
    int[] y = parse(b);
    for (int i = 0; i < 3; i++) {
      int c = Integer.compare(x[i], y[i]);
      if (c != 0) {
        return c;
      }
    }
    return 0;
  }

  private static int[] parse(String cedarVersion) {
    String[] parts = cedarVersion.trim().split("\\.");
    if (parts.length != 3) {
      throw new IllegalArgumentException("Not a three-part CEDAR version: " + cedarVersion);
    }
    int[] numbers = new int[3];
    for (int i = 0; i < 3; i++) {
      numbers[i] = Integer.parseInt(parts[i]);
    }
    return numbers;
  }

  /**
   * Orders strings so that runs of digits compare by numeric value, so that {@code 2} sorts before {@code 10} and
   * {@code 1.9} before {@code 1.10}. Ties fall back to plain string order, which keeps the order total.
   */
  public static int compareNumericAware(String a, String b) {
    int i = 0;
    int j = 0;
    while (i < a.length() && j < b.length()) {
      char ca = a.charAt(i);
      char cb = b.charAt(j);
      if (Character.isDigit(ca) && Character.isDigit(cb)) {
        int si = i;
        int sj = j;
        while (i < a.length() && Character.isDigit(a.charAt(i))) {
          i++;
        }
        while (j < b.length() && Character.isDigit(b.charAt(j))) {
          j++;
        }
        String na = a.substring(si, i).replaceFirst("^0+(?=.)", "");
        String nb = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
        int c = na.length() != nb.length() ? Integer.compare(na.length(), nb.length()) : na.compareTo(nb);
        if (c != 0) {
          return c;
        }
      } else {
        if (ca != cb) {
          return Character.compare(ca, cb);
        }
        i++;
        j++;
      }
    }
    int c = Integer.compare(a.length() - i, b.length() - j);
    return c != 0 ? c : a.compareTo(b);
  }
}
