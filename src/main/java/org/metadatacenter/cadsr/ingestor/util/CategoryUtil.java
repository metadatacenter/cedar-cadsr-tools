package org.metadatacenter.cadsr.ingestor.util;

import org.metadatacenter.cadsr.category.schema.CSI;
import org.metadatacenter.cadsr.category.schema.ClassificationScheme;
import org.metadatacenter.cadsr.category.schema.Classifications;
import org.metadatacenter.cadsr.category.schema.Context;
import org.metadatacenter.cadsr.ingestor.category.*;
import org.metadatacenter.cadsr.ingestor.util.Constants.CedarServer;
import org.metadatacenter.model.ModelNodeNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Unmarshaller;
import java.io.*;
import java.util.*;

import static org.metadatacenter.cadsr.ingestor.util.Constants.CADSR_CATEGORY_SCHEMA_ORG_ID;

public class CategoryUtil {

  private static final Logger logger = LoggerFactory.getLogger(CategoryUtil.class);

  public static Classifications getClassifications(InputStream is) throws JAXBException,
      IOException {
    JAXBContext jaxbContext = JAXBContext.newInstance(Classifications.class);
    Unmarshaller jaxbUnmarshaller = jaxbContext.createUnmarshaller();
    InputStream cleanIs = GeneralUtil.processInvalidXMLCharacters(is);
    return (Classifications) jaxbUnmarshaller.unmarshal(new InputStreamReader(cleanIs, Constants.CHARSET));
  }

  public static List<Category> classificationsToCategoriesList(Classifications classifications) {

    List<Category> categories = new ArrayList<>();

    for (Context context : classifications.getContext()) {

      // Level 1 (contexts only group schemes beneath them)
      Category ctxCategory = generateCategory(context.getPreferredName(), Optional.empty(), Optional.empty(),
          Optional.empty(),
          Optional.empty(), Optional.empty(), context.getVersion().toString(), CADSR_CATEGORY_SCHEMA_ORG_ID, false);
      addCategoryToList(ctxCategory, categories);

      // Level 2 (classification schemes only group items beneath them)
      for (ClassificationScheme cs : context.getClassificationScheme()) {
        String version = cs.getVersion() != null ? cs.getVersion().toString() : "1";
        Category csCategory = generateCategory(cs.getPreferredName(), Optional.of(ctxCategory.getLocalId()),
            Optional.empty(),
            Optional.of(cs.getPublicId().toString()), Optional.ofNullable(cs.getLongName()), Optional.empty(),
            version, ctxCategory.getUniqueId(), false);
        addCategoryToList(csCategory, categories);

        // Levels 3 and beyond. Every item goes into the one list, so an item is compared with its
        // siblings under the same scheme and not only with its own descendants.
        for (CSI csi : cs.getCSI()) {
          classificationSchemeItemToCategories(csi, Optional.of(ctxCategory.getLocalId()),
              Optional.of(csCategory.getLocalId()), csCategory.getUniqueId(), categories);
        }
      }
    }
    CategoryStats.getInstance().numberOfInputCategories = categories.size();
    return categories;
  }

  public static List<Category> classificationSchemeItemToCategories(CSI csi, Optional<String> ctxLocalId,
                                                                    Optional<String> csLocalId, String parentUniqueId
      , List<Category> categories) {

    Category category = generateCategory(csi.getClassificationSchemeItemName(), ctxLocalId, csLocalId,
        Optional.of(csi.getPublicId().toString()), Optional.empty(), Optional.of(csi.getClassificationSchemeItemType()),
        csi.getVersion().toString(), parentUniqueId, true);

    addCategoryToList(category, categories);

    for (CSI csiChildren : csi.getCSI()) {
      classificationSchemeItemToCategories(csiChildren, ctxLocalId, csLocalId, category.getUniqueId(), categories);
    }

    return categories;
  }

  /**
   * Category names should be unique at the same level. In order to ensure that, we add a suffix for categories that
   * have the same name at the same level
   */
  public static List<Category> addCategoryToList(Category newCategory, List<Category> categories) {

    // Collected before any is moved: removing by index while walking the indexes shifted every later
    // one, so with two existing matches one was renamed twice and the other not at all.
    List<Category> categoriesWithSameName = new ArrayList<>();
    for (Category category : categories) {
      if (newCategory.getParentUniqueId().equals(category.getParentUniqueId()) && newCategory.getName().equals(category.getName())) {
        logger.warn("Found two categories with the same name at the same level! Name: " + category.getName() + ". Category Ids: " + category.getUniqueId() + "; " + newCategory.getUniqueId());
        categoriesWithSameName.add(category);
      }
    }

    // Update names of categories with the same name than newCategory
    for (Category existingCategory : categoriesWithSameName) {
      categories.remove(existingCategory);
      String existingCategoryNewName = existingCategory.getName() + " " + existingCategory.getVersion();
      logger.info("Updating category name to avoid confusion: " + existingCategory.getName() + " (" + existingCategory.getUniqueId() + ")" + " -> " + existingCategoryNewName);
      existingCategory.setName(existingCategoryNewName);
      categories.add(existingCategory);
    }

    // Update name of newCategory
    if (!categoriesWithSameName.isEmpty()) {
      String newName = newCategory.getName() + " " + newCategory.getVersion();
      logger.info("Updating category name to avoid confusion: " + newCategory.getName() + " (" + newCategory.getUniqueId() + ")" + " -> " + newName);
      newCategory.setName(newName);
    }

    categories.add(newCategory);

    return categories;
  }

  private static Category generateCategory(String name, Optional<String> ctxLocalId, Optional<String> csLocalId,
                                           Optional<String> publicId,
                                           Optional<String> longName, Optional<String> type, String version,
                                           String parentUniqueId, boolean attachable) {

    String categoryPublicId = publicId.isPresent() ? publicId.get() : null;
    String localId = generateCategoryLocalId(name, publicId, version);
    String cadsrId = generateCadsrCategoryId(localId, ctxLocalId, csLocalId);
    String uniqueId = generateCdeCategoryUniqueId(name, publicId, version, parentUniqueId);
    String categoryName = longName.isPresent() ? longName.get().trim() : name.trim();
    String description = longName.isPresent() ? longName.get().trim() : name.trim();
    String categoryType = type.isPresent() ? type.get() : null;

    return new Category(categoryPublicId, version, localId, cadsrId, uniqueId, categoryName, description,
        categoryType, parentUniqueId, attachable);
  }

  public static String generateCategoryLocalId(String name, Optional<String> publicId, String version) {
    final String separator = "_";
    String categoryId = (publicId.isPresent() ? publicId.get() : name) + separator + "V" + version;
    return categoryId.replaceAll("\\s", "").replaceAll("/", ""); // Remove spaces and slashes
  }

  public static String generateCadsrCategoryId(String categoryLocalId, Optional<String> ctxLocalId,
                                               Optional<String> csLocalId) {
    String categoryId = CADSR_CATEGORY_SCHEMA_ORG_ID;
    if (ctxLocalId.isPresent()) {
      if (csLocalId.isPresent()) {
        return categoryId + "/" + ctxLocalId.get() + "/" + csLocalId.get() + "/" + categoryLocalId;
      } else {
        return categoryId + "/" + ctxLocalId.get() + "/" + categoryLocalId;
      }
    } else {
      return categoryId + "/" + categoryLocalId;
    }
  }

  public static String generateCdeCategoryUniqueId(String name, Optional<String> publicId,
                                                   String version, String parentCategoryUniqueId) {

    String categoryId = generateCategoryLocalId(name, publicId, version);
    return parentCategoryUniqueId + "/" + categoryId;

  }

  /**
   * Generates a hash code based on the attributes of a category. This hash code is used to identify changes in the
   * category and decide if it should be updated in CEDAR. Given that the goal is to keep categories updated in
   * CEDAR, this function needs to focus only on the attributes that CEDAR stores for categories.
   */
  public static String generateCategoryHashCode(Category category) {
    return generateCategoryHashCode(category.toCedarCategory());
  }

  public static String generateCategoryHashCode(CedarCategory cedarCategory) {
    return GeneralUtil.getSha1(
        cedarCategory.getId() + cedarCategory.getName() + cedarCategory.getDescription() + cedarCategory.isAttachable());
  }

  public static Map<String, CategorySummary> generateExistingCategoriesMap(CedarServer server,
                                                                           String apiKey) throws IOException {
    // In the order of the tree, each category before those under it.
    Map<String, CategorySummary> existingCategoriesMap = new LinkedHashMap<>();
    CedarCategory currentCedarCategoryTree = CedarServices.getCedarCategoryTree(server, apiKey);
    return addCdeCategoriesToMap(currentCedarCategoryTree.getChildren(), existingCategoriesMap);
  }

  public static Map<String, CategorySummary> extractCdeCategoriesMap(Map<String, CategorySummary> allCategories) {
    Map<String, CategorySummary> cdeCategories = new LinkedHashMap<>();
    for (String categoryUniqueId : allCategories.keySet()) {
      // Ignore the root NCI caDSR category
      if (categoryUniqueId.startsWith(CADSR_CATEGORY_SCHEMA_ORG_ID) &&
          !categoryUniqueId.equals(CADSR_CATEGORY_SCHEMA_ORG_ID)) {
        cdeCategories.put(categoryUniqueId, allCategories.get(categoryUniqueId));
      }
    }
    return cdeCategories;
  }

  /**
   * Reads a list of CedarCategory objects and stores caDSR's into a map (key: category unique id; value:
   * CategorySummary). People's own categories share the tree. They need no identifier and can repeat one, so they are
   * passed over, and caDSR's are looked for under them too.
   * @return Categories map
   */
  private static Map<String, CategorySummary> addCdeCategoriesToMap(List<CedarCategory> categories, Map<String,
      CategorySummary> categoriesMap) {
    for (CedarCategory category : categories) {
      String id = category.getId();
      if (id != null && id.startsWith(CADSR_CATEGORY_SCHEMA_ORG_ID)) {
        if (categoriesMap.containsKey(id)) {
          throw new InternalError("Category already in map: " + id);
        }
        String categoryHash = CategoryUtil.generateCategoryHashCode(category);
        categoriesMap.put(id, new CategorySummary(category.getCedarId(),
            category.getParentCategoryCedarId(), categoryHash));
      }
      addCdeCategoriesToMap(category.getChildren(), categoriesMap);
    }
    return categoriesMap;
  }

  /**
   * The categories of a map in tree order, each after those under it. CEDAR refuses to delete a category that has
   * children, so this is the order to delete them in.
   */
  public static List<CategorySummary> childrenFirst(Map<String, CategorySummary> categories) {
    List<CategorySummary> childrenFirst = new ArrayList<>(categories.values());
    Collections.reverse(childrenFirst);
    return childrenFirst;
  }

  /**
   * Deletes caDSR descendants, preserving the CEDAR and caDSR roots.
   */
  public static void deleteAllNciCadsrCategories(CedarServer cedarEnvironment, String apiKey) throws IOException {
    Map<String, CategorySummary> allCategoriesMap =
        Collections.unmodifiableMap(CategoryUtil.generateExistingCategoriesMap(cedarEnvironment, apiKey));
    // Keep only the CDE categories (ignoring the top-level CDE category)
    Map<String, CategorySummary> existingCdeCategoriesMap = CategoryUtil.extractCdeCategoriesMap(allCategoriesMap);
    for (CategorySummary categorySummary : childrenFirst(existingCdeCategoriesMap)) {
      CedarServices.deleteCategory(categorySummary.getCedarId(), cedarEnvironment, apiKey);
    }
  }
}
