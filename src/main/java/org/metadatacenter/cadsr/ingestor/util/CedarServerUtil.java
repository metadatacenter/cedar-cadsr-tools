package org.metadatacenter.cadsr.ingestor.util;

import org.metadatacenter.model.CedarResourceType;

import java.io.UnsupportedEncodingException;
import java.util.List;
import java.util.stream.Collectors;

import static org.metadatacenter.cadsr.ingestor.util.Constants.*;
import static org.metadatacenter.constant.CedarQueryParameters.QP_RESOURCE_TYPES;

public class CedarServerUtil {

  // Tests route CEDAR requests to a loopback HTTP server.
  private static String serverBaseUrlOverride;

  static void overrideServerBaseUrl(String baseUrl) {
    serverBaseUrlOverride = baseUrl;
  }

  public static CedarServer toCedarServerFromServerName(String targetServer) {
    if (targetServer.compareToIgnoreCase(CedarServer.LOCAL.name()) == 0) {
      return CedarServer.LOCAL;
    }
    else if (targetServer.compareToIgnoreCase(CedarServer.STAGING.name()) == 0) {
      return CedarServer.STAGING;
    }
    else if (targetServer.compareToIgnoreCase(CedarServer.PRODUCTION.name()) == 0) {
      return CedarServer.PRODUCTION;
    }
    else {
      throw new IllegalArgumentException("Invalid target environment: " +
          targetServer + ". Allowed values: local, staging, production");
    }
  }

  public static CedarServer toCedarServerFromHostName(String cedarHost) {
    if (cedarHost.compareToIgnoreCase(LOCAL_CEDAR_HOST) == 0) {
      return CedarServer.LOCAL;
    }
    else if (cedarHost.compareToIgnoreCase(STAGING_CEDAR_HOST) == 0) {
      return CedarServer.STAGING;
    }
    else if (cedarHost.compareToIgnoreCase(PRODUCTION_CEDAR_HOST) == 0) {
      return CedarServer.PRODUCTION;
    }
    else {
      throw new IllegalArgumentException("Invalid cedar host: " + cedarHost);
    }
  }

  public static String getResourceServerUrl(CedarServer cedarServer) {
    if (serverBaseUrlOverride != null) {
      return serverBaseUrlOverride + "/resource";
    }
    if (Constants.CedarServer.LOCAL.equals(cedarServer)) {
      return LOCAL_RESOURCE_SERVER_URL;
    } else if (Constants.CedarServer.STAGING.equals(cedarServer)) {
      return STAGING_RESOURCE_SERVER_URL;
    } else if (Constants.CedarServer.PRODUCTION.equals(cedarServer)) {
      return PRODUCTION_RESOURCE_SERVER_URL;
    }
    throw new RuntimeException("Invalid target environment");
  }

  public static String getRepoServerUrl(CedarServer cedarServer) {
    if (serverBaseUrlOverride != null) {
      return serverBaseUrlOverride + "/repo";
    }
    if (Constants.CedarServer.LOCAL.equals(cedarServer)) {
      return LOCAL_REPO_SERVER_URL;
    } else if (Constants.CedarServer.STAGING.equals(cedarServer)) {
      return STAGING_REPO_SERVER_URL;
    } else if (Constants.CedarServer.PRODUCTION.equals(cedarServer)) {
      return PRODUCTION_REPO_SERVER_URL;
    }
    throw new RuntimeException("Invalid target environment");
  }

  public static String getCategoriesRestEndpoint(CedarServer cedarServer) {
    String serverUrl = getResourceServerUrl(cedarServer);
    return serverUrl + "/categories";
  }

  public static String getCategoryRestEndpoint(String categoryId, CedarServer cedarServer) throws UnsupportedEncodingException {
    categoryId = GeneralUtil.encodeIfNeeded(categoryId);
    String serverUrl = getResourceServerUrl(cedarServer);
    return serverUrl + "/categories/" + categoryId;
  }

  public static String getCategoryTreeEndpoint(CedarServer cedarServer) {
    String serverUrl = getResourceServerUrl(cedarServer);
    return serverUrl + "/categories/tree";
  }

  private static String folderSelector(String value) {
    if (value.contains("%")) value = java.net.URLDecoder.decode(value, java.nio.charset.StandardCharsets.UTF_8);
    String selector = org.metadatacenter.id.CedarResourceAddress.selector(value);
    return selector.contains("/") ? selector : "folders/" + selector;
  }

  public static String getTemplatesEndpoint(String folderId, CedarServer cedarServer) throws UnsupportedEncodingException {
    String resourceServerUrl = CedarServerUtil.getResourceServerUrl(cedarServer);
    folderId = java.net.URLEncoder.encode(folderSelector(folderId), java.nio.charset.StandardCharsets.UTF_8);
    return resourceServerUrl + "/templates?folder_id=" + folderId;
  }

  public static String getTemplateFieldEndPoint(String fieldId, CedarServer cedarServer) throws UnsupportedEncodingException {
    String serverUrl = getResourceServerUrl(cedarServer);
    fieldId = GeneralUtil.encodeIfNeeded(org.metadatacenter.id.CedarResourceAddress.pathId(fieldId));
    return serverUrl + "/template-fields/" + fieldId;
  }

  public static String getTemplateFieldReportEndPoint(String fieldId, CedarServer cedarServer) throws UnsupportedEncodingException {
    return getTemplateFieldEndPoint(fieldId, cedarServer) + "/report";
  }

  public static String getSearchEndPoint(String q, List<CedarResourceType> resourceTypes, CedarServer cedarServer) {
    String url = getResourceServerUrl(cedarServer) + "/search?";
    if (q != null && q.length() > 0) {
      url += "q=" + q + "&";
    }
    if (resourceTypes != null && resourceTypes.size() > 0) {
      String types = resourceTypes.stream().map(CedarResourceType::getValue).collect(Collectors.joining(","));
      url += QP_RESOURCE_TYPES + "=" + types;
    }
    return url;
  }

}
