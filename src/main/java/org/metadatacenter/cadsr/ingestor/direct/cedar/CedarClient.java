package org.metadatacenter.cadsr.ingestor.direct.cedar;

import com.fasterxml.jackson.databind.JsonNode;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The CEDAR resource-server operations the direct importer uses. Every operation addresses a CEDAR artifact by its
 * full identity. None of them reaches a terminology service, an ontology loader or BioPortal.
 */
public interface CedarClient {

  /** An artifact body together with the entity tag that guards the next conditional write. */
  record Versioned(JsonNode body, @Nullable String etag) {
    public @Nullable String id() {
      return body.path("@id").asText(null);
    }
  }

  /** Summary metadata for one folder entry returned by a paginated folder extract. */
  record FolderItem(String id, @Nullable String status, @Nullable String version, @Nullable String lastUpdatedOn) {
  }

  /** Stable resource server address for the plan, without authentication information. */
  default String endpoint() {
    return "in-memory";
  }

  // Reads

  /** The identities of the artifacts of one resource type directly inside a folder, in server order. */
  List<String> listFolder(String folderId, String resourceType) throws CedarCallException;

  /** Folder entries with status/version/timestamp metadata when available, in server order. */
  default List<FolderItem> listFolderItems(String folderId, String resourceType) throws CedarCallException {
    return listFolder(folderId, resourceType).stream()
        .map(id -> new FolderItem(id, null, null, null))
        .toList();
  }

  Versioned getValueConstraint(String id) throws CedarCallException;

  Versioned getField(String id) throws CedarCallException;

  /** The category tree, or null when the deployment has none. */
  @Nullable JsonNode getCategoryTree() throws CedarCallException;

  // Writes to value constraints

  /** Creates a draft definition from minimal YAML and returns it with its minted identity at version 0.0.1. */
  Versioned createValueConstraint(String folderId, String yaml) throws CedarCallException;

  Versioned replaceValueConstraint(String id, JsonNode body, @Nullable String etag) throws CedarCallException;

  /** Publishes a draft definition at the given version and returns the published revision. */
  Versioned publishValueConstraint(String id, String newVersion, @Nullable String etag) throws CedarCallException;

  // Writes to fields

  /** Creates a draft field from minimal YAML, which may contain a {@code constraint} binding. */
  Versioned createField(String folderId, String yaml) throws CedarCallException;

  Versioned replaceField(String id, JsonNode body, @Nullable String etag) throws CedarCallException;

  Versioned publishField(String id, String newVersion, @Nullable String etag) throws CedarCallException;

  // Commands

  /**
   * Creates the successor draft of a published revision in the same version series and returns its identity. Works
   * for fields and value constraints alike.
   */
  String createDraftSuccessor(String publishedId, String newVersion, String folderId) throws CedarCallException;

  void attachCategories(String artifactId, List<String> categoryIds) throws CedarCallException;
}
