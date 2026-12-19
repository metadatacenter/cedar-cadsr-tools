package org.metadatacenter.cadsr.ingestor.direct.plan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.direct.cedar.CedarClient.FolderItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Local disk cache of immutable published CEDAR artifacts ({@code bibo:published}), keyed by resource server endpoint,
 * artifact kind and identity.
 *
 * <p>A cached entry is reused only when the live folder listing still contains the artifact as {@code bibo:published}
 * with the exact same {@code pav:version} and {@code pav:lastUpdatedOn}. Drafts are never cached, and deleted or
 * replaced artifacts automatically miss the cache and are fetched live.
 */
public final class InventoryCache {

  public static final String FORMAT = "cadsr-inventory-cache/1";
  public static final String KIND_CONSTRAINT = "constraint";
  public static final String KIND_FIELD = "field";

  private static final Logger logger = LoggerFactory.getLogger(InventoryCache.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final JsonNodeFactory F = JsonNodeFactory.instance;

  private record Entry(String kind, String id, String version, String lastUpdatedOn, JsonNode body) {
  }

  private final @Nullable Path path;
  private final @Nullable String endpoint;
  private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
  private final AtomicBoolean dirty = new AtomicBoolean(false);
  private final AtomicInteger hits = new AtomicInteger(0);
  private final AtomicInteger misses = new AtomicInteger(0);

  private InventoryCache(@Nullable Path path, @Nullable String endpoint) {
    this.path = path;
    this.endpoint = endpoint;
  }

  /** A no-op cache that never stores or returns entries. */
  public static InventoryCache disabled() {
    return new InventoryCache(null, null);
  }

  /** Opens an existing cache for {@code endpoint}, or starts an empty one if absent or corrupt. */
  public static InventoryCache open(Path path, String endpoint) {
    InventoryCache cache = new InventoryCache(path, endpoint);
    if (Files.notExists(path)) {
      return cache;
    }
    try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
      String headerLine = reader.readLine();
      if (headerLine == null) {
        return cache;
      }
      JsonNode header = MAPPER.readTree(headerLine);
      if (!FORMAT.equals(header.path("format").asText()) || !endpoint.equals(header.path("endpoint").asText())) {
        return cache;
      }
      String line;
      while ((line = reader.readLine()) != null) {
        if (line.isBlank()) {
          continue;
        }
        JsonNode node = MAPPER.readTree(line);
        String kind = node.path("kind").textValue();
        String id = node.path("id").textValue();
        String version = node.path("version").textValue();
        String updated = node.path("lastUpdatedOn").textValue();
        JsonNode body = node.get("body");
        if (kind != null && id != null && version != null && updated != null && body != null && body.isObject()
            && Inventory.PUBLISHED.equals(body.path("bibo:status").asText(null))
            && id.equals(body.path("@id").textValue())) {
          cache.entries.put(key(kind, id), new Entry(kind, id, version, updated, body));
        }
      }
    } catch (IOException e) {
      logger.warn("Ignoring unreadable inventory cache {}: {}", path, e.getMessage());
      cache.entries.clear();
    }
    return cache;
  }

  /** Returns the cached published artifact body if the live folder entry still matches it, else null. */
  public @Nullable JsonNode getPublished(String kind, @Nullable FolderItem liveItem) {
    if (path == null || liveItem == null || !Inventory.PUBLISHED.equals(liveItem.status())) {
      misses.incrementAndGet();
      return null;
    }
    String version = liveItem.version();
    String updated = liveItem.lastUpdatedOn();
    if (version == null || version.isBlank() || updated == null || updated.isBlank()) {
      misses.incrementAndGet();
      return null;
    }
    Entry entry = entries.get(key(kind, liveItem.id()));
    if (entry != null && version.equals(entry.version()) && updated.equals(entry.lastUpdatedOn())) {
      hits.incrementAndGet();
      return entry.body();
    }
    misses.incrementAndGet();
    return null;
  }

  /** Records an immutable published artifact into the cache. Drafts and incomplete records are ignored. */
  public void putIfPublished(String kind, @Nullable JsonNode body) {
    if (path == null || body == null || !body.isObject()) {
      return;
    }
    if (!Inventory.PUBLISHED.equals(body.path("bibo:status").asText(null))) {
      return;
    }
    String id = body.path("@id").textValue();
    String version = body.path("pav:version").textValue();
    String updated = body.path("pav:lastUpdatedOn").textValue();
    if (id == null || id.isBlank() || version == null || version.isBlank() || updated == null || updated.isBlank()) {
      return;
    }
    Entry next = new Entry(kind, id, version, updated, body);
    Entry previous = entries.put(key(kind, id), next);
    if (previous == null || !version.equals(previous.version()) || !updated.equals(previous.lastUpdatedOn())) {
      dirty.set(true);
    }
  }

  public int hits() {
    return hits.get();
  }

  public int misses() {
    return misses.get();
  }

  public void resetStats() {
    hits.set(0);
    misses.set(0);
  }

  /** Atomically persists updated cache entries when modified. */
  public void save() throws IOException {
    if (path == null || endpoint == null || !dirty.get()) {
      return;
    }
    Path parent = path.toAbsolutePath().getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    Path temporary = Files.createTempFile(parent, ".inventory-cache", ".tmp");
    try {
      Map<String, Entry> ordered = new TreeMap<>(entries);
      try (BufferedWriter writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
        ObjectNode header = F.objectNode().put("format", FORMAT).put("endpoint", endpoint);
        writer.write(MAPPER.writeValueAsString(header));
        writer.newLine();
        for (Entry entry : ordered.values()) {
          ObjectNode row = F.objectNode()
              .put("kind", entry.kind())
              .put("id", entry.id())
              .put("version", entry.version())
              .put("lastUpdatedOn", entry.lastUpdatedOn());
          row.set("body", entry.body());
          writer.write(MAPPER.writeValueAsString(row));
          writer.newLine();
        }
      }
      try {
        Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
      }
      dirty.set(false);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private static String key(String kind, String id) {
    return kind + "\0" + id;
  }
}
