package org.metadatacenter.cadsr.ingestor.direct.mapping;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Mints and reads the CEDAR-owned answer identity of a caDSR permissible value. Ordinary identities use the
 * namespace, the value domain public ID and the exact code. It does not depend on the domain version, the label,
 * the description, the dates or any concept mapping, so relabeling a value or publishing a new domain version keeps
 * the answers recorded against it valid. A code with conflicting meanings requires a distinct identity per
 * value meaning and version. The submitted code alone cannot identify one of those answers.
 *
 * <p>The code is percent-encoded byte by byte, keeping only the RFC 3986 unreserved characters. Encoding is
 * reversible, so {@code 01}, {@code 1} and {@code " 1"} stay distinct and the exact code can be recovered.
 */
public final class CodeIris {

  private CodeIris() {
  }

  public static String iri(String namespace, String domainPublicId, String code) {
    if (code == null || code.isEmpty()) {
      throw new IllegalArgumentException("A permissible value code must not be empty");
    }
    String prefix = namespace.endsWith("/") ? namespace : namespace + "/";
    return prefix + encode(domainPublicId) + "/codes/" + encode(code);
  }

  public static String meaningIri(String namespace, String domainPublicId, String id, String version, String code) {
    if (id.isBlank() || version.isBlank() || code.isEmpty()) {
      throw new IllegalArgumentException("A separate answer requires a value meaning ID, version and code");
    }
    String prefix = namespace.endsWith("/") ? namespace : namespace + "/";
    return prefix + encode(domainPublicId) + "/meanings/" + encode(id) + "/versions/" + encode(version)
        + "/codes/" + encode(code);
  }

  /** The exact submitted code in either canonical identity. Keep the entire IRI to distinguish meanings. */
  public static @Nullable String code(String namespace, String domainPublicId, @Nullable String iri) {
    String prefix = (namespace.endsWith("/") ? namespace : namespace + "/") + encode(domainPublicId) + "/";
    if (iri == null || !iri.startsWith(prefix)) return null;
    String[] parts = iri.substring(prefix.length()).split("/", -1);
    try {
      if (parts.length == 2 && parts[0].equals("codes")) {
        String code = decode(parts[1]);
        return iri.equals(iri(namespace, domainPublicId, code)) ? code : null;
      }
      if (parts.length == 6 && parts[0].equals("meanings") && parts[2].equals("versions")
          && parts[4].equals("codes")) {
        String code = decode(parts[5]);
        String canonical = meaningIri(namespace, domainPublicId, decode(parts[1]), decode(parts[3]), code);
        return iri.equals(canonical) ? code : null;
      }
    } catch (IllegalArgumentException malformed) {
      return null;
    }
    return null;
  }

  static String encode(String text) {
    StringBuilder out = new StringBuilder();
    for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
      int c = b & 0xff;
      if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
          || c == '-' || c == '.' || c == '_' || c == '~') {
        out.append((char) c);
      } else {
        out.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
            .append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
      }
    }
    return out.toString();
  }

  static String decode(String encoded) {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    for (int i = 0; i < encoded.length(); i++) {
      char c = encoded.charAt(i);
      if (c == '%' && i + 2 < encoded.length()) {
        bytes.write(Integer.parseInt(encoded.substring(i + 1, i + 3), 16));
        i += 2;
      } else {
        bytes.write(c);
      }
    }
    return bytes.toString(StandardCharsets.UTF_8);
  }
}
