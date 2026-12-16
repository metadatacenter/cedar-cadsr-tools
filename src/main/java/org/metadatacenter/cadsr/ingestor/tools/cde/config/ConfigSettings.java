package org.metadatacenter.cadsr.ingestor.tools.cde.config;

import org.metadatacenter.cadsr.ingestor.util.Constants.CedarServer;

public class ConfigSettings {

  private boolean updateCategories;
  private boolean deleteCategories;
  private CedarServer cedarEnvironment;
  private String cadsrAdminApikey;
  private String executionFolder;
  private String ftpHost;
  private String ftpUser;
  private String ftpPassword;
  private String ftpCategoriesFolder;
  private String categoriesFilePath;

  public boolean getUpdateCategories() {
    return updateCategories;
  }

  public void setUpdateCategories(boolean updateCategories) {
    this.updateCategories = updateCategories;
  }

  public boolean getDeleteCategories() {
    return deleteCategories;
  }

  public void setDeleteCategories(boolean deleteCategories) {
    this.deleteCategories = deleteCategories;
  }

  public CedarServer getCedarServer() {
    return cedarEnvironment;
  }

  public void setCedarServer(CedarServer cedarEnvironment) {
    this.cedarEnvironment = cedarEnvironment;
  }

  public String getCadsrAdminApikey() {
    return cadsrAdminApikey;
  }

  public void setCadsrAdminApikey(String cadsrAdminApikey) {
    this.cadsrAdminApikey = cadsrAdminApikey;
  }

  public String getExecutionFolder() {
    return executionFolder;
  }

  public void setExecutionFolder(String executionFolder) {
    this.executionFolder = executionFolder;
  }

  public String getFtpHost() {
    return ftpHost;
  }

  public void setFtpHost(String ftpHost) {
    this.ftpHost = ftpHost;
  }

  public String getFtpUser() {
    return ftpUser;
  }

  public void setFtpUser(String ftpUser) {
    this.ftpUser = ftpUser;
  }

  public String getFtpPassword() {
    return ftpPassword;
  }

  public void setFtpPassword(String ftpPassword) {
    this.ftpPassword = ftpPassword;
  }

  public String getFtpCategoriesFolder() {
    return ftpCategoriesFolder;
  }

  public void setFtpCategoriesFolder(String ftpCategoriesFolder) {
    this.ftpCategoriesFolder = ftpCategoriesFolder;
  }

  public String getCategoriesFilePath() {
    return categoriesFilePath;
  }

  public void setCategoriesFilePath(String categoriesFilePath) {
    this.categoriesFilePath = categoriesFilePath;
  }

}
