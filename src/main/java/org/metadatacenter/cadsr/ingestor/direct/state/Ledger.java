package org.metadatacenter.cadsr.ingestor.direct.state;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.model.Versions;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardOpenOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * The durable association between caDSR source identities and CEDAR revisions. The importer writes it after every
 * CEDAR write, so an interrupted run leaves a record of exactly what exists. The planner reads it to reuse published
 * revisions, to resume drafts and to find the head of a domain's version series.
 *
 * <p>The ledger holds CEDAR identities and digests, never credentials or source text. Keep it with the deployment's
 * private operational records, outside Git. Losing it is recoverable: the planner adopts revisions it can prove
 * equal from the CEDAR inventory, as described in {@code docs/direct-cadsr-import.md}.
 */
public final class Ledger {

  public static final String FORMAT = "cadsr-direct-ledger/1";

  /**
   * The CEDAR revision that holds the definition of one domain key.
   *
   * @param cedarVersion  the CEDAR version of the revision, or null when the ledger does not record one
   * @param collisionDigest the order-independent hash of source meaning histories for repeated codes, when present
   * @param status        {@code draft} or {@code published}
   * @param predecessorId the revision this one succeeds, or null for the first revision of a series
   */
  public record DomainEntry(String publicId, String version, String ruleDigest, String constraintId,
                            @Nullable String cedarVersion, String status, @Nullable String predecessorId,
                            @Nullable String collisionDigest) {
    public DomainEntry(String publicId, String version, String ruleDigest, String constraintId,
                       @Nullable String cedarVersion, String status, @Nullable String predecessorId) {
      this(publicId, version, ruleDigest, constraintId, cedarVersion, status, predecessorId, null);
    }

    public DomainKey key() {
      return new DomainKey(publicId, version);
    }

    public boolean published() {
      return "published".equals(status);
    }
  }

  /**
   * The CEDAR field revision the importer last wrote for one CDE key.
   *
   * @param fieldVersion       the version CEDAR reported for the field, or null when it reported none
   * @param stage              one of {@code created}, {@code bound}, {@code published}, {@code verified} or
   *                           {@code verification-failed}
   * @param predecessorId      the published field this revision succeeds, or null
   * @param predecessorVersion the version of that predecessor, or null
   * @param snapshotFile       the snapshot of a field bound in place, or null
   */
  public record FieldEntry(String cdePublicId, String cdeVersion, String fieldId, @Nullable String fieldVersion,
                           String stage, String constraintId, String constraintVersion,
                           @Nullable String predecessorId, @Nullable String predecessorVersion,
                           @Nullable String snapshotFile) {
    public String cdeKey() {
      return cdePublicId + "v" + cdeVersion;
    }
  }

  private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
  private static final JsonNodeFactory F = JsonNodeFactory.instance;

  private static final ObjectMapper LINES = new ObjectMapper()
      .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
  private record Change(ObjectNode event, @Nullable DomainEntry domain, @Nullable FieldEntry field) {}

  /** The ledger file, or null for an in-memory ledger. */
  private final @Nullable Path path;
  private final Map<String, Map<String, DomainEntry>> byPublicId = new TreeMap<>();
  private final Set<String> codeHistory = new HashSet<>();
  private final Map<String, DomainEntry> domains = new TreeMap<>();
  private final Map<String, FieldEntry> fields = new TreeMap<>();
  private final List<ObjectNode> events = new ArrayList<>();

  private Ledger(@Nullable Path path) {
    this.path = path;
  }

  /** An empty ledger that is never written. Used for offline dry runs and tests. */
  public static Ledger inMemory() {
    return new Ledger(null);
  }

  /** Loads the ledger at the path, or starts an empty one that will be written there. */
  public static Ledger open(Path path) throws IOException {
    Ledger ledger = new Ledger(path);
    if (Files.exists(path)) {
      JsonNode root = MAPPER.readTree(Files.readString(path));
      if (!FORMAT.equals(root.path("format").asText())) {
        throw new IOException("Unrecognized ledger format in " + path + ": " + root.path("format").asText());
      }
      var domainNodes = root.path("domains").fields();
      while (domainNodes.hasNext()) {
        JsonNode d = domainNodes.next().getValue();
        ledger.index(new DomainEntry(required(path, d, "publicId"), required(path, d, "version"),
            required(path, d, "ruleDigest"), required(path, d, "constraintId"), text(d, "cedarVersion"),
            required(path, d, "status"), text(d, "predecessorId"), text(d, "collisionDigest")));
      }
      var fieldNodes = root.path("fields").fields();
      while (fieldNodes.hasNext()) {
        var e = fieldNodes.next();
        JsonNode f = e.getValue();
        ledger.fields.put(e.getKey(), new FieldEntry(required(path, f, "cdePublicId"),
            required(path, f, "cdeVersion"), required(path, f, "fieldId"), text(f, "fieldVersion"),
            required(path, f, "stage"), required(path, f, "constraintId"), required(path, f, "constraintVersion"),
            text(f, "predecessorId"), text(f, "predecessorVersion"), text(f, "snapshotFile")));
      }
      for (JsonNode event : root.path("events")) {
        ledger.events.add((ObjectNode) event);
      }
    }
    ledger.replay();
    return ledger;
  }

  /** Historical bindings must not be reassigned just because the new export no longer repeats a code. */
  public synchronized boolean hasCodeHistory(@Nullable String constraintId) {
    return constraintId != null && codeHistory.contains(constraintId);
  }

  private void index(DomainEntry entry) {
    if (entry.collisionDigest() != null) codeHistory.add(entry.constraintId());
    domains.put(entry.key().asString(), entry);
    byPublicId.computeIfAbsent(entry.publicId(), ignored -> new TreeMap<>()).put(entry.version(), entry);
  }

  private Path journal() {
    Path file = Objects.requireNonNull(path, "An in-memory ledger has no journal");
    return file.resolveSibling(file.getFileName() + ".pending");
  }

  // Sync only the changed entry before the next remote operation. Rewriting the full catalog
  // for every draft, publication and binding makes large imports quadratic in disk traffic.
  private void append(Change change) throws IOException {
    if (path == null) return;
    Files.createDirectories(path.toAbsolutePath().getParent());
    byte[] line = LINES.writeValueAsBytes(change);
    ByteBuffer bytes = ByteBuffer.allocate(line.length + 1);
    bytes.put(line).put((byte) '\n').flip();
    try (var channel = FileChannel.open(journal(), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
        StandardOpenOption.APPEND)) {
      while (bytes.hasRemaining()) channel.write(bytes);
      channel.force(true);
    }
  }

  private void replay() throws IOException {
    if (path == null || Files.notExists(journal())) return;
    // A crash before the line terminator must not concatenate a later write to this entry.
    try (var file = FileChannel.open(journal(), StandardOpenOption.READ)) {
      var last = ByteBuffer.allocate(1);
      if (file.size() > 0 && (file.read(last, file.size() - 1) != 1 || last.get(0) != '\n')) {
        throw new IOException("Truncated import history in " + journal());
      }
    }
    try (var input = Files.newBufferedReader(journal())) {
      String line;
      while ((line = input.readLine()) != null) {
        Change change = LINES.readValue(line, Change.class);
        if (change == null || change.event() == null || (change.domain() == null) == (change.field() == null)) {
          throw new IOException("Invalid import entry in " + journal());
        }
        int seq = change.event().path("seq").asInt();
        // A crash after checkpoint replacement but before journal removal can repeat an event.
        if (seq > 0 && seq <= events.size() && events.get(seq - 1).equals(change.event())) continue;
        if (seq != events.size() + 1) throw new IOException("Inconsistent import history in " + journal());
        DomainEntry domain = change.domain();
        FieldEntry field = change.field();
        // The check above admits exactly one of the two.
        if (domain != null) index(domain);
        else if (field != null) fields.put(field.cdeKey(), field);
        events.add(change.event());
      }
    }
  }

  public synchronized Optional<DomainEntry> domain(DomainKey key) {
    return Optional.ofNullable(domains.get(key.asString()));
  }

  /** The published revisions of every version of one domain, newest CEDAR version last. */
  public synchronized List<DomainEntry> series(String domainPublicId) {
    List<DomainEntry> series = new ArrayList<>();
    for (DomainEntry entry : byPublicId.getOrDefault(domainPublicId, Map.of()).values()) {
      if (entry.publicId().equals(domainPublicId) && entry.published() && entry.cedarVersion() != null) {
        series.add(entry);
      }
    }
    series.sort(Comparator.comparing(DomainEntry::cedarVersion, Versions::compareCedar));
    return series;
  }

  public synchronized Optional<FieldEntry> field(String cdePublicId, String cdeVersion) {
    return Optional.ofNullable(fields.get(cdePublicId + "v" + cdeVersion));
  }

  public synchronized List<DomainEntry> domains() {
    return List.copyOf(domains.values());
  }

  public synchronized List<FieldEntry> fields() {
    return List.copyOf(fields.values());
  }

  public synchronized List<ObjectNode> events() {
    return List.copyOf(events);
  }

  public synchronized void putDomain(DomainEntry entry, String operation) throws IOException {
    ObjectNode change = event(operation, entry.key().subject(), entry.constraintId(), entry.cedarVersion());
    append(new Change(change, entry, null));
    index(entry);
    events.add(change);
  }

  public synchronized void putField(FieldEntry entry, String operation) throws IOException {
    ObjectNode change = event(operation, "cde:" + entry.cdeKey(), entry.fieldId(), entry.fieldVersion());
    append(new Change(change, null, entry));
    fields.put(entry.cdeKey(), entry);
    events.add(change);
  }

  private ObjectNode event(String operation, String subject, String id, @Nullable String version) {
    ObjectNode event = F.objectNode();
    event.put("seq", events.size() + 1);
    event.put("at", Instant.now().toString());
    event.put("operation", operation);
    event.put("subject", subject);
    event.put("id", id);
    event.put("version", version);
    return event;
  }

  public synchronized ObjectNode toJson() {
    ObjectNode root = F.objectNode();
    root.put("format", FORMAT);
    ObjectNode d = root.putObject("domains");
    domains.forEach((key, e) -> {
      ObjectNode n = d.putObject(key);
      n.put("cedarVersion", e.cedarVersion());
      n.put("constraintId", e.constraintId());
      n.put("predecessorId", e.predecessorId());
      n.put("publicId", e.publicId());
      n.put("ruleDigest", e.ruleDigest());
      if (e.collisionDigest() != null) n.put("collisionDigest", e.collisionDigest());
      n.put("status", e.status());
      n.put("version", e.version());
    });
    ObjectNode f = root.putObject("fields");
    fields.forEach((key, e) -> {
      ObjectNode n = f.putObject(key);
      n.put("cdePublicId", e.cdePublicId());
      n.put("cdeVersion", e.cdeVersion());
      n.put("constraintId", e.constraintId());
      n.put("constraintVersion", e.constraintVersion());
      n.put("fieldId", e.fieldId());
      n.put("fieldVersion", e.fieldVersion());
      n.put("predecessorId", e.predecessorId());
      n.put("predecessorVersion", e.predecessorVersion());
      n.put("snapshotFile", e.snapshotFile());
      n.put("stage", e.stage());
    });
    ArrayNode log = root.putArray("events");
    events.forEach(log::add);
    return root;
  }

  /** A digest of the domain and field entries. The event log does not participate. */
  public String stateDigest() {
    ObjectNode state = toJson();
    state.remove("events");
    return "sha256:" + org.metadatacenter.cadsr.ingestor.direct.mapping.Canonical.sha256(
        org.metadatacenter.cadsr.ingestor.direct.mapping.Canonical.text(state));
  }

  /** Writes the ledger through a temporary file and an atomic rename, so a crash never leaves a partial file. */
  public synchronized void save() throws IOException {
    if (path == null) {
      return;
    }
    Path parent = path.toAbsolutePath().getParent();
    Files.createDirectories(parent);
    Path temporary = Files.createTempFile(parent, ".ledger", ".tmp");
    MAPPER.writeValue(temporary.toFile(), toJson());
    try (var checkpoint = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
      checkpoint.force(true);
    }
    try {
      Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
    }
    Files.deleteIfExists(journal());
  }

  public synchronized void checkpoint() throws IOException {
    if (path != null && Files.exists(journal())) save();
  }

  private static @Nullable String text(JsonNode node, String name) {
    JsonNode value = node.get(name);
    return value == null || value.isNull() ? null : value.asText();
  }

  /** A value every entry records. The ledger never writes an entry without it. */
  private static String required(Path source, JsonNode node, String name) throws IOException {
    String value = text(node, name);
    if (value == null) {
      throw new IOException("A ledger entry in " + source + " has no " + name + ".");
    }
    return value;
  }
}
