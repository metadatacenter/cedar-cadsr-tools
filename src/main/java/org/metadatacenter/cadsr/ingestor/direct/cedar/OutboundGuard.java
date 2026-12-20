package org.metadatacenter.cadsr.ingestor.direct.cedar;

import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * Refuses every outbound request except one to the configured CEDAR resource server on a route the direct importer
 * needs. Terminology, ontology-load, job and BioPortal routes are refused even on the resource server, so a fallback
 * to the legacy path fails loudly instead of running.
 */
public final class OutboundGuard {

  /** Route fragments the direct importer must never call. */
  public static final List<String> FORBIDDEN_FRAGMENTS = List.of(
      "bioportal", "terminology", "integrated-search", "integrated-retrieve", "validate-term",
      "load-valuesets-ontology", "/ontologies", "/value-sets", "/jobs", "/versions/current", ".owl");

  private final URI base;

  public OutboundGuard(String resourceServerUrl) {
    URI parsed = URI.create(resourceServerUrl.endsWith("/")
        ? resourceServerUrl.substring(0, resourceServerUrl.length() - 1) : resourceServerUrl);
    if (parsed.getHost() == null || parsed.getRawUserInfo() != null || parsed.getRawQuery() != null
        || parsed.getRawFragment() != null || !("http".equalsIgnoreCase(parsed.getScheme())
        || "https".equalsIgnoreCase(parsed.getScheme()))) {
      throw new IllegalArgumentException("Use an HTTP(S) resource server URL without credentials, query or fragment");
    }
    this.base = parsed;
  }

  public String base() {
    return base.toString();
  }

  /** Throws unless the request may be sent. */
  public void check(String method, URI target) throws CedarCallException {
    String route = target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery());
    if (!base.getScheme().equalsIgnoreCase(target.getScheme())
        || !base.getHost().equalsIgnoreCase(target.getHost())
        || base.getPort() != target.getPort()
        || !target.getRawPath().startsWith(base.getRawPath() == null ? "" : base.getRawPath())) {
      throw new CedarCallException(method, route, -1, "Refused: the target is not the configured resource server.");
    }
    String lower = route.toLowerCase(Locale.ROOT);
    for (String fragment : FORBIDDEN_FRAGMENTS) {
      if (lower.contains(fragment)) {
        throw new CedarCallException(method, route, -1,
            "Refused: the direct importer never calls terminology, ontology or BioPortal routes.");
      }
    }
  }
}
