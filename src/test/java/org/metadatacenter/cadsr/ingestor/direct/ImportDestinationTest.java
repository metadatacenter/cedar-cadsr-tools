package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.apply.Applier;
import org.metadatacenter.cadsr.ingestor.direct.cedar.CedarCallException;
import org.metadatacenter.cadsr.ingestor.direct.cedar.HttpCedarClient;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;
import org.metadatacenter.cadsr.ingestor.direct.plan.Planner;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;
import org.metadatacenter.cadsr.ingestor.util.Constants;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
class ImportDestinationTest {

  /** A stored body for inventory records whose content these tests do not inspect. */
  private static final JsonNode EMPTY_BODY = JsonNodeFactory.instance.objectNode();

  @Test void bindsThePlanToTheReviewedFoldersEvenWhenBothAreEmpty() throws Exception {
    var client = new FakeCedar();
    var ledger = Ledger.inMemory();
    var first = ApplierTest.plan(client, ledger, ApplierTest.sharedExport());
    var switched = Inventory.load(client, ApplierTest.FIELDS, ApplierTest.CONSTRAINTS, ledger);
    var source = CadsrXmlReader.readXml("synthetic.xml", ApplierTest.sharedExport());
    var planner = new Planner(ImportOptions.defaults());
    var second = planner.plan(source, switched, ledger);
    var normal = Inventory.load(client, ApplierTest.CONSTRAINTS, ApplierTest.FIELDS, ledger);
    assertNotEquals(planner.plan(source, normal, ledger).digest(), second.digest());
    assertThrows(IllegalArgumentException.class, () ->
        new Applier(client, ledger, ApplierTest.FIELDS, ApplierTest.CONSTRAINTS, null, 5).apply(first));
    assertEquals(0, client.writes());
  }

  @Test void zeroWritesDoesNotMakeAnExcludedCatalogComplete() throws Exception {
    var client = new FakeCedar();
    var ledger = Ledger.inMemory();
    var plan = ApplierTest.plan(client, ledger, ApplierTest.sharedExport().replace("<WORKFLOWSTATUS>RELEASED", "<WORKFLOWSTATUS>DRAFT NEW"));
    ApplierTest.apply(client, ledger, plan);
    var rerun = ApplierTest.plan(client, ledger, ApplierTest.sharedExport().replace("<WORKFLOWSTATUS>RELEASED", "<WORKFLOWSTATUS>DRAFT NEW"));
    var inventory = Inventory.load(client, ApplierTest.CONSTRAINTS, ApplierTest.FIELDS, ledger);
    var result = org.metadatacenter.cadsr.ingestor.direct.apply.Reconciler.reconcile(rerun, inventory, ledger);
    assertEquals(0, rerun.pendingWrites());
    assertTrue(result.path("unconverted").size() > 0);
    assertFalse(result.required("complete").asBoolean());
  }

  @Test void neverPicksAnArbitraryRevisionFromAmbiguousHistory() {
    var base = new Inventory.FieldRecord("a", "10", "1.0.0", "bibo:published", null, EMPTY_BODY);
    var next = new Inventory.FieldRecord("b", "10", "1.1.0", "bibo:published", "a", EMPTY_BODY);
    var fork = new Inventory.FieldRecord("c", "10", "1.1.0", "bibo:draft", "a", EMPTY_BODY);
    var cycle = new Inventory.FieldRecord("a", "10", "1.0.0", "bibo:published", "b", EMPTY_BODY);
    var normal = Inventory.of(List.of(), List.of(next, base), java.util.Map.of());
    assertEquals(next, normal.head(base));
    var ambiguous = Inventory.of(List.of(), List.of(fork, base, next), java.util.Map.of());
    assertEquals(List.of(next, fork), ambiguous.fieldsFor("10", "1.1.0"));
    assertThrows(IllegalArgumentException.class, () -> ambiguous.head(base));
    var loop = Inventory.of(List.of(), List.of(next, cycle), java.util.Map.of());
    assertThrows(IllegalArgumentException.class, () -> loop.head(cycle));
  }

  @Test void explicitProductionUrlHasTheSameOptInAsTheNamedDeployment() {
    assertTrue(DirectImportTool.isProduction(Constants.PRODUCTION_RESOURCE_SERVER_URL));
    assertTrue(DirectImportTool.isProduction("https://RESOURCE.METADATACENTER.ORG.:443/"));
    assertFalse(DirectImportTool.isProduction("http://127.0.0.1:8080"));
    assertThrows(IllegalArgumentException.class,
        () -> new HttpCedarClient("https://user:password@example.org", "test", Duration.ofSeconds(1)));
  }

  @Test void refusesIncompleteInventoriesBeforeTheyCanBecomeCreatePlans() throws Exception {
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var page = new AtomicReference<String>();
    server.createContext("/", exchange -> {
      boolean next = exchange.getRequestURI().getQuery().contains("offset=1&");
      byte[] bytes = (next ? "{\"totalCount\":2,\"resources\":[{\"@id\":\"two\"}]}"
          : Checks.present(page.get(), "the first inventory page the test serves"))
          .getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, bytes.length);
      try (var output = exchange.getResponseBody()) {
        output.write(bytes);
      }
    });
    server.start();
    try {
      var client = new HttpCedarClient("http://127.0.0.1:" + server.getAddress().getPort(), "test",
          Duration.ofSeconds(5));
      String folder = ApplierTest.FIELDS;
      for (String invalid : List.of("{}", "{\"resources\":[]}", "{\"totalCount\":0}",
          "{\"resources\":[],\"totalCount\":1}", "{\"resources\":[{}],\"totalCount\":1}",
          "{\"totalCount\":2,\"resources\":[{\"@id\":\"two\"}]}",
          "{\"totalCount\":3,\"resources\":[{\"@id\":\"one\"}]}")) {
        page.set(invalid);
        assertThrows(CedarCallException.class, () -> client.listFolder(folder, "field"), invalid);
      }
      page.set("{\"totalCount\":2,\"resources\":[{\"@id\":\"one\"}]}");
      assertEquals(List.of("one", "two"), client.listFolder(folder, "field"));
      page.set("{\"totalCount\":0,\"resources\":[]}");
      assertTrue(client.listFolder(folder, "field").isEmpty());
    } finally {
      server.stop(0);
    }
  }
}
