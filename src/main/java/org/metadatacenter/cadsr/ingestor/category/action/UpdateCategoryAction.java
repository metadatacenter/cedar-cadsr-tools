package org.metadatacenter.cadsr.ingestor.category.action;

import org.metadatacenter.cadsr.ingestor.category.CategoryTreeNode;
import org.metadatacenter.cadsr.ingestor.util.CedarServices;
import org.metadatacenter.cadsr.ingestor.util.Constants.CedarServer;

public class UpdateCategoryAction implements CategoryAction {

  private String categoryCedarId;
  private CategoryTreeNode category;

  public UpdateCategoryAction(String categoryCedarId, CategoryTreeNode category) {
    this.categoryCedarId = categoryCedarId;
    this.category = category;
  }

  public String getCategoryCedarId() {
    return categoryCedarId;
  }

  public CategoryTreeNode getCategory() {
    return category;
  }

  @Override
  public void execute(CedarServer cedarEnvironment, String apiKey) {
    CedarServices.updateCategory(categoryCedarId, category, cedarEnvironment, apiKey);
  }
}
