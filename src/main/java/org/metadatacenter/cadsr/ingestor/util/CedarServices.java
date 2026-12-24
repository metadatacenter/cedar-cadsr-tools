package org.metadatacenter.cadsr.ingestor.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.metadatacenter.cadsr.ingestor.direct.model.Versions;
import org.metadatacenter.cadsr.ingestor.category.CategoryStats;
import org.metadatacenter.cadsr.ingestor.category.CategoryTreeNode;
import org.metadatacenter.cadsr.ingestor.category.CedarCategory;
import org.metadatacenter.model.CedarResourceType;
import org.metadatacenter.server.neo4j.cypher.NodeProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.metadatacenter.cadsr.ingestor.util.Constants.*;
import static org.metadatacenter.model.ModelNodeNames.*;

public class CedarServices {

  private static final Logger logger = LoggerFactory.getLogger(CedarServices.class);
  private static final ObjectMapper objectMapper = new ObjectMapper();

  public static Map<String, Object> getFieldById(String fieldId, CedarServer server, String apiKey) throws IOException {
    String fieldEndpoint = CedarServerUtil.getTemplateFieldEndPoint(fieldId, server);
    HttpURLConnection connection = ConnectionUtil.createAndOpenConnection("GET", fieldEndpoint, apiKey);
    int responseCode = connection.getResponseCode();
    if (responseCode == HttpURLConnection.HTTP_OK) {
      String response = ConnectionUtil.readResponseMessage(connection.getInputStream());
      connection.disconnect();
      return JsonUtil.readJsonAsMap(response);
    } else {
      String message = "Error retrieving field: " + ConnectionUtil.readErrorMessage(connection);
      throw new InternalError(message);
    }
  }

  public static Map<String, Object> getFieldReport(String fieldId, CedarServer server, String apiKey) throws IOException {
    String fieldReportEndpoint = CedarServerUtil.getTemplateFieldReportEndPoint(fieldId, server);
    HttpURLConnection connection = ConnectionUtil.createAndOpenConnection("GET", fieldReportEndpoint, apiKey);
    int responseCode = connection.getResponseCode();
    if (responseCode == HttpURLConnection.HTTP_OK) {
      String response = ConnectionUtil.readResponseMessage(connection.getInputStream());
      connection.disconnect();
      return JsonUtil.readJsonAsMap(response);
    } else {
      String message = "Error retrieving field report: " + ConnectionUtil.readErrorMessage(connection);
      throw new InternalError(message);
    }
  }

  public static boolean isFieldInPath(String fieldId, String folderPath, CedarServer cedarServer, String apiKey) throws IOException {
    Map<String, Object> fieldReport = getFieldReport(fieldId, cedarServer, apiKey);
    if (fieldReport.containsKey("parentPath")) {
      if (fieldReport.get("parentPath").equals(folderPath)) {
        return true;
      }
      else {
        return false;
      }
    }
    throw new IllegalArgumentException("Couldn't find parent path");
  }

  /**
   * Search CDE by public identifier (e.g., 6421467) and version (e.g. 1.0.0). This method assumes that the CDEs are
   * stored in the folder Constants.CEDAR_CDES_FOLDER_PATH. Given that we still don't have a way to search by
   * schema:identifier, the method makes, first, a general search call to find all the fields that contain the publicId
   * in their title, because that's the convention that we are using to name CDEs (e.g., Discontinue Participation Date
   * (7514951)). Then, it checks that the version of the fields found matches the version passed as a parameter.
   * Finally, makes an additional call to the '/report' endpoint to check that the field is stored into the
   * Constants.CEDAR_CDES_FOLDER_PATH folder. If all the previous conditions are met, we consider that the CDE is the
   * right one, make a final call to retrieve its content in JSON-LD, and return it as a Map.
   */
  public static Optional<Map<String, Object>> searchCdeByPublicIdAndVersion(String publicId, String version,
                                                                            CedarServer cedarServer, String apiKey) throws IOException {
    String reformattedVersion = Versions.cdeFieldVersion(version);
    List<CedarResourceType> resourceTypes = List.of(CedarResourceType.FIELD);
    String searchEndpoint = CedarServerUtil.getSearchEndPoint(publicId, resourceTypes, cedarServer);
    HttpURLConnection connection = ConnectionUtil.createAndOpenConnection("GET", searchEndpoint, apiKey);
    int responseCode = connection.getResponseCode();
    if (responseCode == HttpURLConnection.HTTP_OK) {
      String response = ConnectionUtil.readResponseMessage(connection.getInputStream());
      connection.disconnect();
      int totalCount = JsonUtil.extractJsonFieldValueAsInt(response, "totalCount");
      if (totalCount > 0) {
        List<JsonNode> resources = JsonUtil.extractJsonFieldAsList(response, "resources");
        for (JsonNode resource : resources) {
          String publicIdFound = resource.get(SCHEMA_ORG_IDENTIFIER).asText();
          String versionFound = resource.get(PAV_VERSION).asText();
          if (publicIdFound.equals(publicId) && versionFound.equals(reformattedVersion)) {
            String fieldId = resource.get(JSON_LD_ID).asText();
            // Check if the field is in the CDE folder
            if (isFieldInPath(fieldId, CEDAR_CDES_FOLDER_PATH, cedarServer, apiKey)) {
              // Retrieve the field's content
              return Optional.of(getFieldById(fieldId, cedarServer, apiKey));
            }
          }
        }
      }
      return Optional.empty();
    } else {
      String message = "Error retrieving CDE: " + ConnectionUtil.readErrorMessage(connection);
      throw new InternalError(message);
    }
  }

  /*** Category Services ***/

  /**
   * Deletes a category, unless it has children or an artifact carries it. CEDAR refuses to delete such a category, so
   * it is kept.
   */
  public static void deleteCategory(String categoryCedarId, CedarServer targetEnvironment, String apiKey) throws IOException {
    String endpoint = CedarServerUtil.getCategoryRestEndpoint(categoryCedarId, targetEnvironment);
    HttpURLConnection connection = ConnectionUtil.createAndOpenOverwritingConnection("DELETE", endpoint, apiKey);
    int responseCode = connection.getResponseCode();
    if (responseCode == HttpURLConnection.HTTP_CONFLICT) {
      logger.warn("Category kept and retired, because it is in use. CEDAR @id: " + categoryCedarId + ": " +
          ConnectionUtil.readErrorMessage(connection));
      retireCategory(endpoint, categoryCedarId, apiKey);
      CategoryStats.getInstance().numberOfCategoriesKept++;
    }
    else if (responseCode != HttpURLConnection.HTTP_NO_CONTENT) {
      String message = "Error deleting category (" + categoryCedarId + "): " +
          ConnectionUtil.readErrorMessage(connection);
      logger.error(message);
      throw new InternalError(message);
    }
    else {
      logger.info("Category deleted successfully. CEDAR @id: " + categoryCedarId);
      CategoryStats.getInstance().numberOfCategoriesDeleted++;
    }
    connection.disconnect();
  }

  private static void retireCategory(String endpoint, String categoryCedarId, String apiKey) {
    try {
      HttpClient client = HttpClient.newHttpClient();
      HttpRequest request = HttpRequest.newBuilder()
          .uri(URI.create(endpoint))
          .header("Authorization", "apiKey " + apiKey)
          .header("Content-Type", "application/merge-patch+json")
          .header("If-Match", "*")
          .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"attachable\":false}", StandardCharsets.UTF_8))
          .build();
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      if (response.statusCode() != HttpURLConnection.HTTP_OK) {
        logger.warn("Could not retire in-use category (" + categoryCedarId + "): HTTP " + response.statusCode()
            + " " + response.body());
      }
    } catch (Exception e) {
      logger.warn("Could not retire in-use category (" + categoryCedarId + "): " + e.getMessage());
    }
  }

  /**
   * Uploads a category to CEDAR, including its children
   */
  public static String createCategory(CategoryTreeNode category, String cedarParentCategoryId,
                                    CedarServer server, String apiKey) {

    Map<String, Object> categoryFieldsMap = new HashMap<>();
    categoryFieldsMap.put(SCHEMA_ORG_IDENTIFIER, category.getUniqueId());
    categoryFieldsMap.put(SCHEMA_ORG_NAME, category.getName());
    categoryFieldsMap.put(SCHEMA_ORG_DESCRIPTION, category.getDescription());
    categoryFieldsMap.put(NodeProperty.PARENT_CATEGORY_ID.getValue(), cedarParentCategoryId);
    categoryFieldsMap.put(NodeProperty.ATTACHABLE.getValue(), category.isAttachable());

    String cedarCategoryId = null;
    HttpURLConnection conn = null;
    try {
      Thread.sleep(50);
      logger.info("Creating category with unique id: " + category.getUniqueId());
      String payload = objectMapper.writeValueAsString(categoryFieldsMap);
      String url = CedarServerUtil.getCategoriesRestEndpoint(server);
      conn = ConnectionUtil.createAndOpenConnection("POST", url, apiKey);
      OutputStream os = conn.getOutputStream();
      os.write(payload.getBytes(StandardCharsets.UTF_8));
      os.flush();
      int responseCode = conn.getResponseCode();
      if (responseCode != HttpURLConnection.HTTP_OK && responseCode != HttpURLConnection.HTTP_CREATED) {
        logger.error("Error creating category: " + category.getUniqueId());
        GeneralUtil.logErrorMessage(conn);
      } else {
        String response = ConnectionUtil.readResponseMessage(conn.getInputStream());
        cedarCategoryId = JsonUtil.extractJsonFieldValueAsText(response, "@id");
        logger.info("Category created successfully: " + category.getUniqueId() + "; CEDAR Category Id: " + cedarCategoryId);
        CategoryStats.getInstance().numberOfCategoriesCreated++;
        for (CategoryTreeNode categoryTreeNode : category.getChildren()) {
          createCategory(categoryTreeNode, cedarCategoryId, server, apiKey);
        }
      }
    } catch (JsonProcessingException e) {
      logger.error(e.toString());
    } catch (IOException e) {
      logger.error(e.toString());
    } catch (InterruptedException e) {
      logger.error(e.getMessage());
    } finally {
      if (conn != null) {
        conn.disconnect();
      }
    }
    return cedarCategoryId;
  }

  public static CedarCategory getCedarCategoryTree(Constants.CedarServer targetEnvironment, String apiKey) throws IOException {
    String endpoint = CedarServerUtil.getCategoryTreeEndpoint(targetEnvironment);
    HttpURLConnection conn = null;
    CedarCategory categoryTree = null;
    try {
      conn = ConnectionUtil.createAndOpenConnection("GET", endpoint, apiKey);
      int responseCode = conn.getResponseCode();
      if (responseCode >= HttpURLConnection.HTTP_BAD_REQUEST) {
        GeneralUtil.logErrorMessage(conn);
      } else {
        String response = ConnectionUtil.readResponseMessage(conn.getInputStream());
        categoryTree = objectMapper.readValue(response, CedarCategory.class);
      }
    } finally {
      if (conn != null) {
        conn.disconnect();
      }
    }
    return categoryTree;
  }

  public static void updateCategory(String categoryCedarId, CategoryTreeNode category, CedarServer server,
                                    String apiKey) {

    Map<String, Object> categoryFieldsMap = new HashMap<>();
    categoryFieldsMap.put(SCHEMA_ORG_IDENTIFIER, category.getUniqueId());
    categoryFieldsMap.put(SCHEMA_ORG_NAME, category.getName());
    categoryFieldsMap.put(SCHEMA_ORG_DESCRIPTION, category.getDescription());
    categoryFieldsMap.put(NodeProperty.ATTACHABLE.getValue(), category.isAttachable());

    HttpURLConnection conn = null;
    try {
      String payload = objectMapper.writeValueAsString(categoryFieldsMap);
      String url = CedarServerUtil.getCategoryRestEndpoint(categoryCedarId, server);
      conn = ConnectionUtil.createAndOpenOverwritingConnection("PUT", url, apiKey);
      OutputStream os = conn.getOutputStream();
      os.write(payload.getBytes(StandardCharsets.UTF_8));
      os.flush();
      int responseCode = conn.getResponseCode();
      if (responseCode != HttpURLConnection.HTTP_OK) {
        logger.error("Error updating category: " + category.getUniqueId());
        GeneralUtil.logErrorMessage(conn);
      }
      else {
        logger.info("Category updated successfully. Id: " + category.getUniqueId() + "; CEDAR @id: " + categoryCedarId);
        CategoryStats.getInstance().numberOfCategoriesUpdated++;
      }
    } catch (JsonProcessingException e) {
      logger.error(e.toString());
    } catch (IOException e) {
      logger.error(e.toString());
    } finally {
      if (conn != null) {
        conn.disconnect();
      }
    }
  }

  /*** Template Services ***/

  public static String createTemplate(Map<String, Object> templateMap, String cedarFolderId,
                                      CedarServer cedarServer, String apiKey) throws RuntimeException, IOException {

    HttpURLConnection conn = null;
    String cedarTemplateId = null;
    try {

      String templatesEndpoint = CedarServerUtil.getTemplatesEndpoint(cedarFolderId, cedarServer);
      String payload = objectMapper.writeValueAsString(templateMap);
      conn = ConnectionUtil.createAndOpenConnection("POST", templatesEndpoint, apiKey);
      OutputStream os = conn.getOutputStream();
      os.write(payload.getBytes(StandardCharsets.UTF_8));
      os.flush();
      int responseCode = conn.getResponseCode();
      if (responseCode >= HttpURLConnection.HTTP_BAD_REQUEST) {
        ConnectionUtil.logErrorMessageAndThrowException("Error creating template", conn);
      } else {
        // Read the template @id
        String response = ConnectionUtil.readResponseMessage(conn.getInputStream());
        cedarTemplateId = JsonUtil.extractJsonFieldValueAsText(response, JSON_LD_ID);
        logger.info("Template created successfully. CEDAR Id: " + cedarTemplateId);
      }
    } finally {
      if (conn != null) {
        conn.disconnect();
      }
    }
    return cedarTemplateId;
  }

}
