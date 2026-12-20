package org.metadatacenter.cadsr.ingestor.direct.cedar;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.id.CedarResourceAddress;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * The resource-server client of the direct importer. Every request passes the {@link OutboundGuard} first, carries
 * the API key only in the {@code Authorization} header and uses the conditional-write conventions of CEDAR
 * artifacts: {@code If-Match} on replacement and publication. Reads are retried twice on a retryable failure;
 * writes are never retried automatically, because the ledger and a fresh plan make a repeated run safe instead.
 */
public final class HttpCedarClient implements CedarClient {

  public static final String JSON = "application/json";
  public static final String YAML = "application/yaml";
  private static final int PAGE = 500;
  private static final int BODY_EXCERPT = 600;

  private final OutboundGuard guard;
  private final String apiKey;
  private final HttpClient http;
  private final Duration timeout;
  private final ObjectMapper mapper = new ObjectMapper();

  public HttpCedarClient(String resourceServerUrl, String apiKey, Duration timeout) {
    this(resourceServerUrl, apiKey, timeout, HttpClient.newBuilder()
        .connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build());
  }

  HttpCedarClient(String resourceServerUrl, String apiKey, Duration timeout, HttpClient http) {
    this.guard = new OutboundGuard(resourceServerUrl);
    if (apiKey == null || apiKey.isBlank()) {
      throw new IllegalArgumentException("A CEDAR API key is required");
    }
    this.apiKey = apiKey;
    this.timeout = Objects.requireNonNull(timeout);
    this.http = Objects.requireNonNull(http);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Reads

  @Override
  public String endpoint() {
    return guard.base();
  }

  @Override
  public List<String> listFolder(String folderId, String resourceType) throws CedarCallException {
    return listFolderItems(folderId, resourceType).stream().map(FolderItem::id).toList();
  }

  @Override
  public List<FolderItem> listFolderItems(String folderId, String resourceType) throws CedarCallException {
    // A partial inventory would make existing artifacts look absent and risk duplicate writes.
    var seen = new LinkedHashSet<String>();
    var items = new java.util.ArrayList<FolderItem>();
    int expected = -1;
    String folderPath = encode(CedarResourceAddress.pathId(folderSelector(folderId)));
    int offset = 0;
    while (true) {
      String route = "/folders/" + folderPath + "/contents-extract?resource_types=" + resourceType
          + "&field_names=schema:identifier,pav:version,bibo:status,pav:lastUpdatedOn&offset=" + offset
          + "&limit=" + PAGE;
      JsonNode page = send("GET", route, null, null, null, true).body();
      JsonNode resources = page == null ? null : page.path("resources");
      if (resources == null || !resources.isArray() || !page.path("totalCount").isIntegralNumber()
          || !page.path("totalCount").canConvertToInt()) {
        throw new CedarCallException("GET", route, 200, "Incomplete folder inventory");
      }
      int total = page.get("totalCount").intValue();
      if (total < 0 || (expected != -1 && total != expected) || resources.size() > total - offset
          || (resources.isEmpty() && offset < total)
          || (page.has("currentOffset") && page.path("currentOffset").asInt(-1) != offset)) {
        throw new CedarCallException("GET", route, 200, "Inconsistent folder pagination");
      }
      expected = total;
      for (JsonNode resource : resources) {
        String id = resource.path("@id").textValue();
        if (id == null || id.isBlank() || !seen.add(id)) {
          throw new CedarCallException("GET", route, 200, "Missing or repeated artifact identity");
        }
        items.add(new FolderItem(id, text(resource, "bibo:status"), text(resource, "pav:version"),
            text(resource, "pav:lastUpdatedOn")));
      }
      offset += resources.size();
      if (offset == total) {
        return List.copyOf(items);
      }
    }
  }

  private static @Nullable String text(JsonNode node, String field) {
    JsonNode v = node.get(field);
    return v == null || v.isNull() ? null : v.asText(null);
  }

  @Override
  public Versioned getValueConstraint(String id) throws CedarCallException {
    return send("GET", "/value-constraints/" + encode(id), null, null, null, true);
  }

  @Override
  public Versioned getField(String id) throws CedarCallException {
    return send("GET", "/template-fields/" + encode(id), null, null, null, true);
  }

  @Override
  public @Nullable JsonNode getCategoryTree() throws CedarCallException {
    try {
      return send("GET", "/categories/tree", null, null, null, true).body();
    } catch (CedarCallException e) {
      if (e.status() == 404) {
        return null;
      }
      throw e;
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Writes

  @Override
  public Versioned createValueConstraint(String folderId, String yaml) throws CedarCallException {
    return send("POST", "/value-constraints?folder_id=" + encode(folderSelector(folderId)), YAML, yaml, null, false);
  }

  @Override
  public Versioned replaceValueConstraint(String id, JsonNode body, @Nullable String etag)
      throws CedarCallException {
    return send("PUT", "/value-constraints/" + encode(id), JSON, write(body), etag, false);
  }

  @Override
  public Versioned publishValueConstraint(String id, String newVersion, @Nullable String etag)
      throws CedarCallException {
    ObjectNode body = mapper.createObjectNode().put("newVersion", newVersion);
    send("PATCH", "/value-constraints/" + encode(id) + "/publication", JSON, write(body), etag, false);
    return getValueConstraint(id);
  }

  @Override
  public Versioned createField(String folderId, String yaml) throws CedarCallException {
    return send("POST", "/template-fields?folder_id=" + encode(folderSelector(folderId)), YAML, yaml, null, false);
  }

  @Override
  public Versioned replaceField(String id, JsonNode body, @Nullable String etag) throws CedarCallException {
    return send("PUT", "/template-fields/" + encode(id), JSON, write(body), etag, false);
  }

  @Override
  public Versioned publishField(String id, String newVersion, @Nullable String etag) throws CedarCallException {
    ObjectNode body = mapper.createObjectNode().put("newVersion", newVersion);
    send("PATCH", "/template-fields/" + encode(id) + "/publication", JSON, write(body), etag, false);
    return getField(id);
  }

  @Override
  public String createDraftSuccessor(String publishedId, String newVersion, String folderId)
      throws CedarCallException {
    ObjectNode body = mapper.createObjectNode()
        .put("@id", publishedId)
        .put("newVersion", newVersion)
        .put("folderId", folderId)
        .put("propagateSharing", true);
    JsonNode response = send("POST", "/command/create-draft-artifact", JSON, write(body), null, false).body();
    String id = response.path("@id").asText(null);
    if (id == null || id.equals(publishedId)) {
      throw new CedarCallException("POST", "/command/create-draft-artifact", 200,
          "The response did not identify a new draft.");
    }
    return id;
  }

  @Override
  public void attachCategories(String artifactId, List<String> categoryIds) throws CedarCallException {
    ObjectNode body = mapper.createObjectNode().put("artifactId", artifactId);
    ArrayNode ids = body.putArray("categoryIds");
    categoryIds.forEach(ids::add);
    send("POST", "/command/attach-categories", JSON, write(body), null, false);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Transport

  private Versioned send(String method, String route, @Nullable String contentType, @Nullable String body,
                         @Nullable String etag, boolean retry) throws CedarCallException {
    URI target = URI.create(guard.base() + route);
    guard.check(method, target);
    int attempts = retry ? 3 : 1;
    CedarCallException last = null;
    for (int attempt = 1; attempt <= attempts; attempt++) {
      try {
        return once(method, route, target, contentType, body, etag);
      } catch (CedarCallException e) {
        last = e;
        if (!e.retryable() || attempt == attempts) {
          throw e;
        }
        try {
          Thread.sleep(500L * attempt);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw e;
        }
      }
    }
    throw last;
  }

  private Versioned once(String method, String route, URI target, @Nullable String contentType,
                         @Nullable String body, @Nullable String etag) throws CedarCallException {
    HttpRequest.Builder builder = HttpRequest.newBuilder(target)
        .timeout(timeout)
        .header("Accept", JSON)
        .header("Authorization", "apiKey " + apiKey);
    if (etag != null) {
      builder.header("If-Match", etag);
    }
    if (body != null) {
      builder.header("Content-Type", contentType);
      builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
    } else {
      builder.method(method, HttpRequest.BodyPublishers.noBody());
    }
    HttpResponse<String> response;
    try {
      response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new CedarCallException(method, route, -1, e.getClass().getSimpleName() + ": " + e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new CedarCallException(method, route, -1, "Interrupted");
    }
    int status = response.statusCode();
    String text = response.body() == null ? "" : response.body();
    if (status < 200 || status >= 300) {
      throw new CedarCallException(method, route, status,
          text.length() > BODY_EXCERPT ? text.substring(0, BODY_EXCERPT) + "..." : text);
    }
    JsonNode json;
    try {
      json = text.isBlank() ? mapper.createObjectNode() : mapper.readTree(text);
    } catch (JsonProcessingException e) {
      throw new CedarCallException(method, route, status, "The response is not JSON.");
    }
    return new Versioned(json, response.headers().firstValue("ETag").orElse(null));
  }

  private String write(JsonNode body) {
    try {
      return mapper.writeValueAsString(body);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  /** The folder selector the resource server accepts, derived from a folder IRI or UUID as the legacy tool does. */
  static String folderSelector(String value) {
    String decoded = value.contains("%") ? URLDecoder.decode(value, StandardCharsets.UTF_8) : value;
    String selector = CedarResourceAddress.selector(decoded);
    return selector.contains("/") ? selector : "folders/" + selector;
  }
}
