package org.metadatacenter.cadsr.ingestor.direct.cedar;

/**
 * A CEDAR request that failed or was refused before it was sent. The message names the method, the route and the
 * status, and includes a bounded excerpt of the response body. It never includes the API key.
 */
public class CedarCallException extends Exception {

  private final int status;
  private final String method;
  private final String route;

  public CedarCallException(String method, String route, int status, String message) {
    super(method + " " + route + " => " + (status < 0 ? "no response" : status) + ": " + message);
    this.status = status;
    this.method = method;
    this.route = route;
  }

  /** The HTTP status, or -1 when no response arrived or the guard refused the request. */
  public int status() {
    return status;
  }

  public String method() {
    return method;
  }

  public String route() {
    return route;
  }

  /** Whether repeating the same request later can succeed without any change to the input. */
  public boolean retryable() {
    return status < 0 || status == 429 || status >= 500;
  }
}
