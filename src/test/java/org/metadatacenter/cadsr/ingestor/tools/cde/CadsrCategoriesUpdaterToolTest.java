package org.metadatacenter.cadsr.ingestor.tools.cde;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.xml.bind.JAXBContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metadatacenter.cadsr.category.schema.CSI;
import org.metadatacenter.cadsr.category.schema.ClassificationScheme;
import org.metadatacenter.cadsr.category.schema.Classifications;
import org.metadatacenter.cadsr.category.schema.Context;
import org.metadatacenter.cadsr.ingestor.util.StubCedar;
import org.metadatacenter.cadsr.ingestor.util.StubFtp;
import org.metadatacenter.cadsr.ingestor.util.StubCedar.Reply;
import org.metadatacenter.cadsr.ingestor.util.StubCedar.Request;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.metadatacenter.cadsr.ingestor.util.Constants.CADSR_CATEGORY_SCHEMA_ORG_ID;

@Tag("integration")
class CadsrCategoriesUpdaterToolTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String KEY = "cadsr-admin-key";
  private static final String FOLDER_UUID = "0f2a3b4c-1111-2222-3333-444455556666";

  private static final String CIP = CADSR_CATEGORY_SCHEMA_ORG_ID + "/CIP_V2.31";
  private static final String NCIA = CIP + "/2857181_V1";
  private static final String RIDER = NCIA + "/2812022_V1";
  private static final String RIDER_SUB = RIDER + "/9000001_V1";
  private static final String GONE = CADSR_CATEGORY_SCHEMA_ORG_ID + "/GONE_V1";
  private static final String NCI_STANDARDS = CADSR_CATEGORY_SCHEMA_ORG_ID + "/NCIStandards_V1";
  private static final String PRO = NCI_STANDARDS + "/5675693_V1";
  private static final String MSAS = PRO + "/5840828_V1";

  /** CEDAR changes or deletes a category only for a request that says which revision it means. */
  private static final Reply REVISION_REQUIRED = new Reply(428, "{\"message\": \"If-Match is required\"}");

  private StubCedar cedar;
  /** CEDAR's categories, by CEDAR identifier, as the run leaves them. */
  private final Map<String, ObjectNode> categories = new LinkedHashMap<>();
  /** The CEDAR identifiers of the categories that some artifact carries, which CEDAR refuses to delete. */
  private final Set<String> onArtifacts = new HashSet<>();

  @BeforeEach
  void startCedar() throws Exception {
    cedar = StubCedar.start();
    category("root", "ROOT", "Root", null, false);
    category("cedar-cadsr", CADSR_CATEGORY_SCHEMA_ORG_ID, "NCI caDSR", "root", true);
    category("cedar-cip", CIP, "CIP", "cedar-cadsr", false);
    category("cedar-ncia", NCIA, "NCIA Projects (former name)", "cedar-cip", false);
    category("cedar-gone", GONE, "Gone", "cedar-cadsr", false);
    serveTheCategoryTree();
  }

  @AfterEach
  void stopCedar() {
    cedar.close();
  }

  @Test
  void refusesAnInvalidArchiveBeforeDeletingAnything(@TempDir Path dir) throws Exception {
    Path invalid = zip(dir.resolve("categories.zip"), "unrelated.txt", "no categories");
    assertThrows(IOException.class, () -> CadsrCategoriesUpdaterTool.main(new String[]{
        "-k", KEY, "-s", "local", "-t", "-d", "-G", invalid.toString(), "-x", dir.toString()}));
    assertTrue(cedar.requests().isEmpty());
    try (var contents = Files.list(dir)) {
      assertEquals(List.of(invalid), contents.toList());
    }
  }

  @Test
  void updatesOnlyCategoriesAndKeepsTheCallersFiles(@TempDir Path dir) throws Exception {
    Path categoriesZip = zip(dir.resolve("categories.zip"), "categories.xml", classificationsXml());
    Path executionDir = Files.createDirectory(dir.resolve("execution"));
    Path marker = Files.writeString(executionDir.resolve("keep.txt"), "preserve");
    CadsrCategoriesUpdaterTool.main(new String[]{
        "-k", KEY, "-f", "https://repo.metadatacenter.orgx/folders/" + FOLDER_UUID, "-s", "local",
        "-t", "-G", categoriesZip.toString(), "-x", executionDir.toString()});

    // Categories: the missing ones exist under the right parents, the renamed one has its new name, the gone one is gone.
    assertEquals(cedarId(NCIA), parentOf(RIDER), "a new category goes under the existing one it belongs to");
    assertEquals(cedarId(RIDER), parentOf(RIDER_SUB), "a new category goes under the new one it belongs to");
    assertEquals("cedar-cadsr", parentOf(NCI_STANDARDS), "a new context goes under caDSR's root");
    assertEquals(cedarId(NCI_STANDARDS), parentOf(PRO));
    assertEquals(cedarId(PRO), parentOf(MSAS));
    assertEquals("NCIA Projects", categories.get("cedar-ncia").get("schema:name").asText());
    assertFalse(categories.containsKey("cedar-gone"));
    assertEquals("cedar-cip", cedarId(CIP), "an unchanged category keeps its identifier");
    assertFalse(categories.get(cedarId(NCI_STANDARDS)).get("attachable").asBoolean(), "contexts are grouping-only");
    assertFalse(categories.get(cedarId(PRO)).get("attachable").asBoolean(), "classification schemes are grouping-only");
    assertTrue(categories.get(cedarId(RIDER)).get("attachable").asBoolean(), "classification scheme items are attachable");
    assertTrue(categories.get(cedarId(RIDER_SUB)).get("attachable").asBoolean(), "sub-items are attachable");
    assertTrue(categories.get(cedarId(MSAS)).get("attachable").asBoolean(), "leaf items are attachable");
    assertEquals(1, cedar.requests("PUT", "/resource/categories/").size(), "only the changed category is updated");
    assertTrue(Files.isRegularFile(marker));
    assertTrue(cedar.requests().stream().allMatch(req -> req.path().startsWith("/resource/categories")));
  }

  @Test
  void aRunFetchesTheNewestArchivesFromNcisFtpServer(@TempDir Path dir) throws Exception {
    Path executionDir = dir.resolve("execution");
    try (StubFtp ftp = new StubFtp("cadsr", "secret")) {
      ftp.file("categories", "categories-2026-01.zip", new byte[0], LocalDate.of(2026, 1, 1))
          .file("categories", "categories-2026-09.zip", zipBytes("categories.xml", classificationsXml()),
              LocalDate.of(2026, 9, 1));

      CadsrCategoriesUpdaterTool.main(new String[]{
          "-k", KEY, "-f", "https://repo.metadatacenter.orgx/folders/" + FOLDER_UUID, "-s", "local",
          "-t", "-g", "categories", "-h", ftp.address(), "-u", "cadsr", "-p", "secret", "-x", executionDir.toString()});
    }

    assertEquals(cedarId(NCIA), parentOf(RIDER), "the categories came from the newest archive");
    try (var contents = Files.list(executionDir)) {
      assertEquals(0, contents.count());
    }
  }

  /** The delete option removes every caDSR category from CEDAR, and keeps caDSR's root for the next run. */
  @Test
  void deletingCategoriesKeepsCaDsrsRoot() throws Exception {
    CadsrCategoriesUpdaterTool.main(new String[]{
        "-k", KEY, "-f", "https://repo.metadatacenter.orgx/folders/" + FOLDER_UUID, "-s", "local", "-d"});

    assertEquals(List.of("root", "cedar-cadsr"), List.copyOf(categories.keySet()));
  }

  /**
   * People's own categories share the tree with caDSR's and carry no caDSR identifier. The run leaves them alone,
   * and finds caDSR's root wherever it is, one of them included.
   */
  @Test
  void categoriesThatAreNotCaDsrsAreLeftAlone(@TempDir Path dir) throws Exception {
    category("cedar-cdes", null, "CDEs", "root");
    category("cedar-cadsr", CADSR_CATEGORY_SCHEMA_ORG_ID, "NCI caDSR", "cedar-cdes");
    category("cedar-lab", null, "Example Lab", "root");
    category("cedar-study", "", "Cancer studies", "cedar-lab");
    category("cedar-other", "", "Community standards", "root");
    category("cedar-code", "LAB-1", "Coded", "cedar-lab");
    category("cedar-code-again", "LAB-1", "Coded elsewhere", "cedar-other");
    Map<String, ObjectNode> before = new LinkedHashMap<>(categories);
    before.keySet().removeAll(List.of("cedar-ncia", "cedar-gone"));

    update(dir);

    assertEquals(cedarId(NCIA), parentOf(RIDER));
    assertEquals("cedar-cadsr", parentOf(NCI_STANDARDS));
    assertFalse(categories.containsKey("cedar-gone"));
    before.forEach((cedarId, category) -> assertEquals(category, categories.get(cedarId)));
  }

  /** CEDAR refuses to delete a category that has children, so a branch that caDSR dropped goes from its leaves up. */
  @Test
  void aBranchThatCaDsrDroppedIsDeletedFromItsLeavesUp(@TempDir Path dir) throws Exception {
    category("cedar-gone-scheme", GONE + "/1_V1", "Gone scheme", "cedar-gone");
    category("cedar-gone-item", GONE + "/1_V1/2_V1", "Gone item", "cedar-gone-scheme");
    category("cedar-gone-item-2", GONE + "/1_V1/3_V1", "Gone item 2", "cedar-gone-scheme");
    category("cedar-gone-sub", GONE + "/1_V1/2_V1/4_V1", "Gone sub-item", "cedar-gone-item");

    update(dir);

    assertTrue(categories.keySet().stream().noneMatch(cedarId -> cedarId.startsWith("cedar-gone")), categories::toString);
    assertEquals(5, cedar.requests("DELETE", "/resource/categories/").size(), "each is deleted once");
  }

  /** A category that caDSR dropped stays while an artifact carries it, with those above it, and the run goes on. */
  @Test
  void aDroppedCategoryThatArtifactsCarryIsKept(@TempDir Path dir) throws Exception {
    category("cedar-gone-used", GONE + "/1_V1", "Gone, in use", "cedar-gone", true);
    category("cedar-gone-unused", GONE + "/2_V1", "Gone, not in use", "cedar-gone", true);
    onArtifacts.add("cedar-gone-used");

    update(dir);

    assertTrue(categories.containsKey("cedar-gone-used"));
    assertFalse(categories.get("cedar-gone-used").get("attachable").asBoolean(), "in-use dropped category is retired");
    assertTrue(categories.containsKey("cedar-gone"), "it is above one that stays");
    assertFalse(categories.containsKey("cedar-gone-unused"));
    assertEquals(cedarId(NCIA), parentOf(RIDER), "the new categories are still created");
  }

  private void update(Path dir) throws Exception {
    Path archive = zip(dir.resolve("categories.zip"), "categories.xml", classificationsXml());
    CadsrCategoriesUpdaterTool.main(new String[]{"-k", KEY, "-f",
        "https://repo.metadatacenter.orgx/folders/" + FOLDER_UUID, "-s", "local", "-t", "-G", archive.toString(),
        "-x", dir.resolve("execution").toString()});
  }

  private void category(String cedarId, String identifier, String name, String parent) {
    category(cedarId, identifier, name, parent, true);
  }

  private void category(String cedarId, String identifier, String name, String parent, boolean attachable) {
    ObjectNode node = JSON.createObjectNode();
    node.put("@id", cedarId);
    node.put("schema:identifier", identifier);
    node.put("schema:name", name);
    node.put("schema:description", name);
    node.put("parentCategoryId", parent);
    node.put("attachable", attachable);
    categories.put(cedarId, node);
  }

  private void serveTheCategoryTree() {
    cedar.answer("GET", "/resource/categories/tree", request -> new Reply(200, tree("root").toString()));
    cedar.answer("POST", "/resource/categories", request -> {
      JsonNode body = read(request);
      String cedarId = "cedar-new-" + categories.size();
      category(cedarId, body.get("schema:identifier").asText(), body.get("schema:name").asText(),
          body.get("parentCategoryId").asText(), body.path("attachable").asBoolean(true));
      return new Reply(201, "{\"@id\": \"" + cedarId + "\"}");
    });
    cedar.answer("PUT", "/resource/categories/", request -> {
      if (request.ifMatch() == null) {
        return REVISION_REQUIRED;
      }
      ObjectNode category = categories.get(idInPath(request));
      JsonNode body = read(request);
      category.put("schema:name", body.get("schema:name").asText());
      category.put("schema:description", body.get("schema:description").asText());
      if (body.has("attachable")) {
        category.put("attachable", body.get("attachable").asBoolean());
      }
      return new Reply(200, category.toString());
    });
    cedar.answer("PATCH", "/resource/categories/", request -> {
      if (request.ifMatch() == null) {
        return REVISION_REQUIRED;
      }
      ObjectNode category = categories.get(idInPath(request));
      JsonNode body = read(request);
      if (body.has("schema:name")) {
        category.put("schema:name", body.get("schema:name").asText());
      }
      if (body.has("schema:description")) {
        category.put("schema:description", body.get("schema:description").asText());
      }
      if (body.has("attachable")) {
        category.put("attachable", body.get("attachable").asBoolean());
      }
      return new Reply(200, category.toString());
    });
    cedar.answer("DELETE", "/resource/categories/", request -> {
      if (request.ifMatch() == null) {
        return REVISION_REQUIRED;
      }
      String cedarId = idInPath(request);
      if (onArtifacts.contains(cedarId) || categories.values().stream()
          .anyMatch(category -> cedarId.equals(category.path("parentCategoryId").asText(null)))) {
        return new Reply(409, "{\"message\": \"Categories with children or attached artifacts can not be deleted\"}");
      }
      categories.remove(cedarId);
      return new Reply(204, null);
    });
  }

  private ObjectNode tree(String cedarId) {
    ObjectNode node = categories.get(cedarId).deepCopy();
    ArrayNode children = node.putArray("children");
    for (ObjectNode category : categories.values()) {
      if (cedarId.equals(category.path("parentCategoryId").asText(null))) {
        children.add(tree(category.get("@id").asText()));
      }
    }
    return node;
  }

  private String cedarId(String identifier) {
    for (ObjectNode category : categories.values()) {
      if (identifier.equals(category.get("schema:identifier").asText(null))) {
        return category.get("@id").asText();
      }
    }
    throw new AssertionError("CEDAR has no category " + identifier + ": " + categories.keySet());
  }

  private String parentOf(String identifier) {
    return categories.get(cedarId(identifier)).get("parentCategoryId").asText();
  }

  private static String idInPath(Request request) {
    return URLDecoder.decode(request.path().substring("/resource/categories/".length()), StandardCharsets.UTF_8);
  }

  /** The categories the CDEs name: CIP's NCIA projects, one of them with a sub-project, and NCI Standards' MSAS. */
  private static String classificationsXml() throws Exception {
    Classifications classifications = new Classifications();
    CSI rider = item("Rider Project", 2812022);
    rider.getCSI().add(item("Rider Subproject", 9000001));
    classifications.getContext().add(context("CIP", "2.31", scheme("NCIA Projects", 2857181, rider)));
    classifications.getContext().add(context("NCI Standards", "1", scheme("PRO HRQoL", 5675693, item("MSAS", 5840828))));
    StringWriter xml = new StringWriter();
    JAXBContext.newInstance(Classifications.class).createMarshaller().marshal(classifications, xml);
    return xml.toString();
  }

  private static Context context(String name, String version, ClassificationScheme scheme) {
    Context context = new Context();
    context.setPreferredName(name);
    context.setVersion(new BigDecimal(version));
    context.getClassificationScheme().add(scheme);
    return context;
  }

  private static ClassificationScheme scheme(String name, int publicId, CSI item) {
    ClassificationScheme scheme = new ClassificationScheme();
    scheme.setPreferredName(name);
    scheme.setLongName(name);
    scheme.setPublicId(BigInteger.valueOf(publicId));
    scheme.setVersion(new BigDecimal("1"));
    scheme.getCSI().add(item);
    return scheme;
  }

  private static CSI item(String name, int publicId) {
    CSI item = new CSI();
    item.setClassificationSchemeItemName(name);
    item.setClassificationSchemeItemType("CATEGORY_TYPE");
    item.setPublicId(BigInteger.valueOf(publicId));
    item.setVersion(new BigDecimal("1"));
    return item;
  }

  private static Path zip(Path zip, String entry, String content) throws IOException {
    Files.write(zip, zipBytes(entry, content));
    return zip;
  }

  private static byte[] zipBytes(String entry, String content) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream out = new ZipOutputStream(bytes)) {
      out.putNextEntry(new ZipEntry(entry));
      out.write(content.getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
    }
    return bytes.toByteArray();
  }

  private static JsonNode read(Request request) {
    try {
      return JSON.readTree(request.body());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
