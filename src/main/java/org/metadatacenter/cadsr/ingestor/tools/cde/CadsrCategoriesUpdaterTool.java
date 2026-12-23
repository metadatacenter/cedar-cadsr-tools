package org.metadatacenter.cadsr.ingestor.tools.cde;

import org.apache.commons.io.FileUtils;
import org.metadatacenter.cadsr.ingestor.category.Category;
import org.metadatacenter.cadsr.ingestor.category.CategoryStats;
import org.metadatacenter.cadsr.ingestor.category.CategorySummary;
import org.metadatacenter.cadsr.ingestor.category.action.CategoryActionsProcessor;
import org.metadatacenter.cadsr.ingestor.category.action.CreateCategoryAction;
import org.metadatacenter.cadsr.ingestor.category.action.DeleteCategoryAction;
import org.metadatacenter.cadsr.ingestor.category.action.UpdateCategoryAction;
import org.metadatacenter.cadsr.ingestor.tools.cde.config.ConfigSettings;
import org.metadatacenter.cadsr.ingestor.tools.cde.config.ConfigSettingsParser;
import org.metadatacenter.cadsr.ingestor.util.CategoryUtil;
import org.metadatacenter.cadsr.ingestor.util.Constants;
import org.metadatacenter.cadsr.ingestor.util.Constants.CedarServer;
import org.metadatacenter.cadsr.ingestor.util.FtpUtil;
import org.metadatacenter.cadsr.ingestor.util.UnzipUtility;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.xml.bind.JAXBException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class CadsrCategoriesUpdaterTool {

  private static final Logger logger = LoggerFactory.getLogger(CadsrCategoriesUpdaterTool.class);

  public static void main(String[] args) throws IOException, JAXBException {
    ConfigSettings settings = ConfigSettingsParser.parse(args);
    if (settings.getDeleteCategories() && !settings.getUpdateCategories()) {
      CategoryUtil.deleteAllNciCadsrCategories(settings.getCedarServer(), settings.getCadsrAdminApikey());
      return;
    }

    CategoryStats.resetStats();
    Path parent = Files.createDirectories(Path.of(settings.getExecutionFolder()));
    Path work = Files.createTempDirectory(parent, "classifications-");
    try {
      String archive = settings.getCategoriesFilePath();
      if (archive == null) {
        archive = FtpUtil.downloadMostRecentFile(settings.getFtpHost(), settings.getFtpUser(),
            settings.getFtpPassword(), settings.getFtpCategoriesFolder(), work.toString()).getAbsolutePath();
      }
      Path unpacked = work.resolve(Constants.UNZIPPED_FOLDER);
      UnzipUtility.unzip(archive, unpacked.toString());
      List<Path> documents;
      try (var files = Files.walk(unpacked)) {
        documents = files.filter(Files::isRegularFile)
            .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xml")).toList();
      }
      if (documents.size() != 1) {
        throw new IOException("Expected one classification XML document in the archive");
      }
      List<Category> categories;
      try (var input = Files.newInputStream(documents.get(0))) {
        categories = CategoryUtil.classificationsToCategoriesList(CategoryUtil.getClassifications(input));
      }
      if (categories.isEmpty()) {
        throw new IOException("Refusing an empty classification update");
      }
      if (settings.getDeleteCategories()) {
        CategoryUtil.deleteAllNciCadsrCategories(settings.getCedarServer(), settings.getCadsrAdminApikey());
      }
      updateCategories(categories, settings.getCedarServer(), settings.getCadsrAdminApikey());
    } finally {
      FileUtils.deleteDirectory(work.toFile());
    }
  }

  private static void updateCategories(List<Category> newCategories, CedarServer cedarEnvironment,
                                       String apiKey) throws IOException {

    // Generate map with existing Categories based on the current Category Tree in CEDAR
    logger.info("Retrieving current NCI caDSR categories from CEDAR.");
    Map<String, CategorySummary> allCategoriesMap =
        Collections.unmodifiableMap(CategoryUtil.generateExistingCategoriesMap(cedarEnvironment, apiKey));
    // Save the identifier of the top-level CDE category
    String cadsrCategoryCedarId = allCategoriesMap.get(Constants.CADSR_CATEGORY_SCHEMA_ORG_ID).getCedarId();
    // Keep only the CDE categories (ignoring the top-level CDE category)
    Map<String, CategorySummary> existingCdeCategoriesMap = CategoryUtil.extractCdeCategoriesMap(allCategoriesMap);
    logger.info("Number of NCI caDSR categories retrieved from CEDAR: " + existingCdeCategoriesMap.size() + ".");
    CategoryStats.getInstance().numberOfExistingCategories = existingCdeCategoriesMap.size();

    // Check category modifications and store them as actions that will be applied later
    logger.info("Checking category changes and generating category actions.");
    List<CreateCategoryAction> createCategoryActions = new ArrayList<>();
    List<UpdateCategoryAction> updateCategoryActions = new ArrayList<>();
    List<DeleteCategoryAction> deleteCategoryActions = new ArrayList<>();
    Map<String, CategorySummary> categoriesToDeleteMap = new LinkedHashMap<>(existingCdeCategoriesMap);
    for (Category newCategory : newCategories) {
      if (existingCdeCategoriesMap.containsKey(newCategory.getUniqueId())) {
        String existingCategoryCedarId = existingCdeCategoriesMap.get(newCategory.getUniqueId()).getCedarId();
        String newCategoryHash = CategoryUtil.generateCategoryHashCode(newCategory);
        if (existingCdeCategoriesMap.get(newCategory.getUniqueId()).getHashCode().equals(newCategoryHash)) {
          // The category exists in CEDAR and it didn't change. Do nothing.
        } else {
          // The category exists in CEDAR and it changed. We'll need to update it.
          updateCategoryActions.add(new UpdateCategoryAction(existingCategoryCedarId,
              newCategory.toCategoryTreeNode()));
        }
      } else {
        // The category is not in CEDAR yet. We'll need to create it. We'll see if its parent is in CEDAR. The fact
        // that the parent category is not in CEDAR means that the parent will have to be created as well. At some
        // point, the top of the hierarchy of categories to be created will point to a parent CEDAR category.
        String parentCategoryCedarId = null;
        if (existingCdeCategoriesMap.containsKey(newCategory.getParentUniqueId())) {
          parentCategoryCedarId = existingCdeCategoriesMap.get(newCategory.getParentUniqueId()).getCedarId();
        }
        createCategoryActions.add(new CreateCategoryAction(newCategory.toCategoryTreeNode(),
            parentCategoryCedarId));
      }
      // Update the map to remove the categories that were already visited.
      categoriesToDeleteMap.remove(newCategory.getUniqueId());
    }

    // The remaining categories in the map are not part of the new caDSR file. We'll delete them from CEDAR.
    for (CategorySummary categorySummary : CategoryUtil.childrenFirst(categoriesToDeleteMap)) {
      deleteCategoryActions.add(new DeleteCategoryAction(categorySummary.getCedarId()));
    }

    // Process category actions
    CategoryActionsProcessor categoryActionsProcessor =
        new CategoryActionsProcessor(createCategoryActions, updateCategoryActions, deleteCategoryActions,
            cadsrCategoryCedarId, cedarEnvironment, apiKey);
    categoryActionsProcessor.logActionsSummary();
    categoryActionsProcessor.executeCategoryActions();
  }
}
