package org.metadatacenter.cadsr.ingestor.util;

import org.metadatacenter.model.BiboStatus;

public final class Constants {

  public static final String TEMPLATE_TYPE = "https://schema.metadatacenter.org/core/Template";

  public enum CedarServer {LOCAL, STAGING, PRODUCTION}

  public static final String LOCAL_CEDAR_HOST = "metadatacenter.orgx";
  public static final String STAGING_CEDAR_HOST = "staging.metadatacenter.org";
  public static final String PRODUCTION_CEDAR_HOST = "metadatacenter.org";

  public static final String LOCAL_RESOURCE_SERVER_URL = "https://resource." + LOCAL_CEDAR_HOST;
  public static final String STAGING_RESOURCE_SERVER_URL = "https://resource." + STAGING_CEDAR_HOST;
  public static final String PRODUCTION_RESOURCE_SERVER_URL = "https://resource." + PRODUCTION_CEDAR_HOST;

  public static final String LOCAL_REPO_SERVER_URL = "https://repo." + LOCAL_CEDAR_HOST;
  public static final String STAGING_REPO_SERVER_URL = "https://repo." + STAGING_CEDAR_HOST;
  public static final String PRODUCTION_REPO_SERVER_URL = "https://repo." + PRODUCTION_CEDAR_HOST;

  // Base schema version for translated forms
  public static final String CEDAR_SCHEMA_VERSION = "1.6.0";

  // Default forms import version (used if the form's xml doesn't have a version)
  public static final String DEFAULT_TEMPLATE_VERSION = "0.0.1";
  public static final String DEFAULT_TEMPLATE_STATUS = BiboStatus.DRAFT.getValue();

  public static final String CHARSET = "UTF-8";

  // Categories
  public static final String CADSR_CATEGORY_SCHEMA_ORG_ID = "CADSR-CATEGORY-ID";
  // Folder and file paths
  public static final String EXECUTION_FOLDER = "cadsr-exec-tmp"; // Temporal folder with files used during execution
  public static final String UNZIPPED_FOLDER = "unzipped";
  // CEDAR CDE folder. Used to check that the CDEs retrieved when searching for them by id are the right ones
  public static final String CEDAR_CDES_FOLDER_PATH = "/Shared/CDE";
}
