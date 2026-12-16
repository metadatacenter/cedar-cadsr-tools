package org.metadatacenter.cadsr.ingestor.direct.cedar;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.Checks;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Request shapes of the resource-server client. The HTTP transport is replaced by an in-memory recorder, so no socket
 * is opened.
 */
class HttpCedarClientTest {

  private static final String BASE = "https://resource.example.org";
  private static final String CONSTRAINT = "https://repo.example.org/value-constraints/0f3c";
  private static final String FOLDER = "https://repo.metadatacenter.org/folders/7c2d5f1e-1111-4222-8333-944455556666";

  record Recorded(String method, URI uri, Map<String, List<String>> headers, @Nullable String body) {
    @Nullable String header(String name) {
      return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name))
          .map(e -> e.getValue().get(0)).findFirst().orElse(null);
    }
  }

  record Reply(int status, String body, @Nullable String etag) {
  }

  /** An HttpClient that records requests and answers from a queue. */
  static final class RecordingHttp extends HttpClient {
    final List<Recorded> requests = new ArrayList<>();
    final Deque<Reply> replies = new ArrayDeque<>();

    RecordingHttp reply(int status, String body, @Nullable String etag) {
      replies.add(new Reply(status, body, etag));
      return this;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws IOException {
      requests.add(new Recorded(request.method(), request.uri(), request.headers().map(), bodyOf(request)));
      Reply reply = replies.isEmpty() ? new Reply(500, "no reply queued", null) : replies.poll();
      return (HttpResponse<T>) new StringResponse(request, reply);
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
      throw new UnsupportedOperationException();
    }

    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler,
                                                            HttpResponse.PushPromiseHandler<T> push) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<CookieHandler> cookieHandler() {
      return Optional.empty();
    }

    @Override
    public Optional<Duration> connectTimeout() {
      return Optional.empty();
    }

    @Override
    public Redirect followRedirects() {
      return Redirect.NEVER;
    }

    @Override
    public Optional<ProxySelector> proxy() {
      return Optional.empty();
    }

    @Override
    public @Nullable SSLContext sslContext() {
      return null;
    }

    @Override
    public @Nullable SSLParameters sslParameters() {
      return null;
    }

    @Override
    public Optional<Authenticator> authenticator() {
      return Optional.empty();
    }

    @Override
    public Version version() {
      return Version.HTTP_1_1;
    }

    @Override
    public Optional<Executor> executor() {
      return Optional.empty();
    }

    private static @Nullable String bodyOf(HttpRequest request) throws IOException {
      Optional<HttpRequest.BodyPublisher> publisher = request.bodyPublisher();
      if (publisher.isEmpty() || publisher.get().contentLength() == 0) {
        return null;
      }
      CompletableFuture<String> done = new CompletableFuture<>();
      List<ByteBuffer> buffers = new ArrayList<>();
      publisher.get().subscribe(new Flow.Subscriber<>() {
        @Override
        public void onSubscribe(Flow.Subscription subscription) {
          subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(ByteBuffer item) {
          buffers.add(item);
        }

        @Override
        public void onError(Throwable throwable) {
          done.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
          int size = buffers.stream().mapToInt(ByteBuffer::remaining).sum();
          ByteBuffer all = ByteBuffer.allocate(size);
          buffers.forEach(all::put);
          done.complete(new String(all.array(), StandardCharsets.UTF_8));
        }
      });
      try {
        return done.get(5, TimeUnit.SECONDS);
      } catch (Exception e) {
        throw new IOException(e);
      }
    }
  }

  record StringResponse(HttpRequest request, Reply reply) implements HttpResponse<String> {
    @Override
    public int statusCode() {
      return reply.status();
    }

    @Override
    public Optional<HttpResponse<String>> previousResponse() {
      return Optional.empty();
    }

    @Override
    public HttpHeaders headers() {
      Map<String, List<String>> map = reply.etag() == null ? Map.of() : Map.of("ETag", List.of(reply.etag()));
      return HttpHeaders.of(map, (a, b) -> true);
    }

    @Override
    public String body() {
      return reply.body();
    }

    @Override
    public Optional<SSLSession> sslSession() {
      return Optional.empty();
    }

    @Override
    public URI uri() {
      return request.uri();
    }

    @Override
    public HttpClient.Version version() {
      return HttpClient.Version.HTTP_1_1;
    }
  }

  private static HttpCedarClient client(RecordingHttp http) {
    return new HttpCedarClient(BASE, "test-key", Duration.ofSeconds(5), http);
  }

  private static String json(Object... keyValues) throws Exception {
    var node = JsonNodeFactory.instance.objectNode();
    for (int i = 0; i < keyValues.length; i += 2) {
      node.put((String) keyValues[i], String.valueOf(keyValues[i + 1]));
    }
    return new ObjectMapper().writeValueAsString(node);
  }

  @Test
  void createSendsYamlWithTheKeyInTheAuthorizationHeaderOnly() throws Exception {
    RecordingHttp http = new RecordingHttp().reply(201, json("@id", CONSTRAINT, "pav:version", "0.0.1"), "\"e1\"");
    String yaml = "type: \"value-constraint\"\nname: \"Synthetic (1v1)\"\ndatatype: \"xsd:string\"\n";
    CedarClient.Versioned created = client(http).createValueConstraint(FOLDER, yaml);

    assertEquals(CONSTRAINT, created.id());
    assertEquals("\"e1\"", created.etag());
    Recorded request = http.requests.get(0);
    assertEquals("POST", request.method());
    assertEquals("/value-constraints", request.uri().getRawPath());
    assertTrue(request.uri().getRawQuery().startsWith("folder_id="), request.uri().toString());
    assertEquals("application/yaml", request.header("Content-Type"));
    assertEquals("apiKey test-key", request.header("Authorization"));
    assertEquals(yaml, request.body());
    assertFalse(request.uri().toString().contains("test-key"));
    assertNull(request.header("If-Match"));
  }

  @Test
  void replacementAndPublicationCarryTheEntityTagAndAnEncodedIdentity() throws Exception {
    RecordingHttp http = new RecordingHttp()
        .reply(200, json("@id", CONSTRAINT), "\"e2\"")
        .reply(200, "", null)
        .reply(200, json("@id", CONSTRAINT, "bibo:status", "bibo:published"), "\"e4\"");
    HttpCedarClient client = client(http);
    client.replaceValueConstraint(CONSTRAINT, JsonNodeFactory.instance.objectNode().put("@id", CONSTRAINT), "\"e1\"");
    CedarClient.Versioned published = client.publishValueConstraint(CONSTRAINT, "1.0.0", "\"e2\"");

    Recorded put = http.requests.get(0);
    assertEquals("PUT", put.method());
    assertEquals("/value-constraints/https%3A%2F%2Frepo.example.org%2Fvalue-constraints%2F0f3c",
        put.uri().getRawPath());
    assertEquals("\"e1\"", put.header("If-Match"));
    assertEquals("application/json", put.header("Content-Type"));

    Recorded patch = http.requests.get(1);
    assertEquals("PATCH", patch.method());
    assertTrue(patch.uri().getRawPath().endsWith("%2F0f3c/publication"));
    assertEquals("\"e2\"", patch.header("If-Match"));
    assertEquals("{\"newVersion\":\"1.0.0\"}", patch.body());

    assertEquals("GET", http.requests.get(2).method(), "Publication is read back");
    assertEquals("bibo:published", published.body().path("bibo:status").asText());
  }

  @Test
  void draftSuccessorUsesTheCommandAndRejectsAResponseWithoutANewIdentity() throws Exception {
    RecordingHttp http = new RecordingHttp()
        .reply(201, json("@id", CONSTRAINT + "-next"), null)
        .reply(201, json("@id", CONSTRAINT), null);
    HttpCedarClient client = client(http);
    assertEquals(CONSTRAINT + "-next", client.createDraftSuccessor(CONSTRAINT, "1.1.0", FOLDER));
    Recorded command = http.requests.get(0);
    assertEquals("/command/create-draft-artifact", command.uri().getRawPath());
    var body = new ObjectMapper().readTree(Checks.present(command.body(), "the body of the command request"));
    assertEquals(CONSTRAINT, body.path("@id").asText());
    assertEquals("1.1.0", body.path("newVersion").asText());
    assertThrows(CedarCallException.class, () -> client.createDraftSuccessor(CONSTRAINT, "1.1.0", FOLDER));
  }

  @Test
  void readsAreRetriedAndWritesAreNot() throws Exception {
    RecordingHttp reads = new RecordingHttp().reply(503, "busy", null).reply(200, json("@id", CONSTRAINT), "\"e\"");
    assertEquals(CONSTRAINT, client(reads).getValueConstraint(CONSTRAINT).id());
    assertEquals(2, reads.requests.size());

    RecordingHttp writes = new RecordingHttp().reply(503, "busy", null).reply(201, json("@id", CONSTRAINT), null);
    CedarCallException e = assertThrows(CedarCallException.class,
        () -> client(writes).createField(FOLDER, "type: \"text-field\"\n"));
    assertEquals(503, e.status());
    assertEquals(1, writes.requests.size());

    RecordingHttp conflict = new RecordingHttp().reply(412, "stale", null);
    CedarCallException stale = assertThrows(CedarCallException.class,
        () -> client(conflict).getField(CONSTRAINT));
    assertEquals(412, stale.status());
    assertEquals(1, conflict.requests.size(), "A client error is not retried");
  }

  @Test
  void aMissingCategoryTreeReadsAsNull() throws Exception {
    RecordingHttp http = new RecordingHttp().reply(404, "", null);
    assertNull(client(http).getCategoryTree());
  }

  @Test
  void aNonJsonResponseIsAFailure() {
    RecordingHttp http = new RecordingHttp().reply(200, "<html>login</html>", null);
    assertThrows(CedarCallException.class, () -> client(http).getField(CONSTRAINT));
  }

  @Test
  void anApiKeyIsRequired() {
    assertThrows(IllegalArgumentException.class,
        () -> new HttpCedarClient(BASE, " ", Duration.ofSeconds(1), new RecordingHttp()));
  }

  @Test
  void theGuardRefusesOtherHostsAndTerminologyRoutes() throws Exception {
    OutboundGuard guard = new OutboundGuard(BASE + "/");
    guard.check("GET", URI.create(BASE + "/value-constraints/x"));
    guard.check("POST", URI.create(BASE + "/command/create-draft-artifact"));
    for (String refused : List.of("https://data.bioontology.org/ontologies/NCIT", "http://resource.example.org/x",
        "https://resource.example.org:8443/x", "https://evil.example.org/value-constraints/x",
        BASE + "/bioportal/search", BASE + "/command/integrated-search", BASE + "/terminology/x",
        BASE + "/command/load-valuesets-ontology", BASE + "/jobs/1", BASE + "/value-sets/x",
        BASE + "/template-fields/x/versions/current", BASE + "/files/cadsr.owl")) {
      assertThrows(CedarCallException.class, () -> guard.check("GET", URI.create(refused)), refused);
    }
  }
}
