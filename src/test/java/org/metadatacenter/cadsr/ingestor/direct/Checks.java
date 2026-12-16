package org.metadatacenter.cadsr.ingestor.direct;

import org.jspecify.annotations.Nullable;

/**
 * Assertions that a value a test depends on is present. Each returns the value so the test can go on to inspect it,
 * and fails with a message that identifies what was missing.
 */
public final class Checks {

  private Checks() {
  }

  /**
   * Returns the value, or fails the test when it is absent.
   *
   * @param value the value the test requires
   * @param what  what the value is, for the failure message
   */
  public static <T> T present(@Nullable T value, String what) {
    if (value == null) {
      throw new AssertionError("Expected " + what + " to be present, but it was null");
    }
    return value;
  }
}
