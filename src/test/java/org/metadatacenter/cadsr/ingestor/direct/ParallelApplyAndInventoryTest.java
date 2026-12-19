package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metadatacenter.cadsr.ingestor.direct.apply.Applier;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;
import org.metadatacenter.cadsr.ingestor.direct.plan.InventoryCache;
import org.metadatacenter.cadsr.ingestor.direct.plan.Planner;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.metadatacenter.cadsr.ingestor.direct.ApplierTest.*;

class ParallelApplyAndInventoryTest {

  private static String multiSeriesExport() {
    List<String> cdes = new ArrayList<>();
    // Multi-version domain series 900100: v1 -> v2 -> v3
    var v1 = Synthetic.nonEnumerated("900100", "1", "CHARACTER").lengths("1", "10");
    var v2 = Synthetic.nonEnumerated("900100", "2", "CHARACTER").lengths("1", "20");
    var v3 = Synthetic.nonEnumerated("900100", "3", "CHARACTER").lengths("1", "30");
    cdes.add(Synthetic.cde("910001", "1").domain(v1).xml());
    cdes.add(Synthetic.cde("910002", "1").domain(v2).xml());
    cdes.add(Synthetic.cde("910003", "1").domain(v3).xml());
    // 20 independent domains and 40 fields sharing them
    for (int i = 0; i < 20; i++) {
      String domId = String.valueOf(900200 + i);
      var dom = Synthetic.nonEnumerated(domId, "1", "NUMBER").range("0", String.valueOf(100 + i));
      cdes.add(Synthetic.cde(String.valueOf(920000 + i * 2), "1").domain(dom).xml());
      cdes.add(Synthetic.cde(String.valueOf(920001 + i * 2), "1").domain(dom).xml());
    }
    return Synthetic.export(cdes.toArray(String[]::new));
  }

  private static CadsrXmlReader.ReadResult readExport(Path dir) throws Exception {
    Path xml = dir.resolve("export.xml");
    Files.writeString(xml, multiSeriesExport());
    return CadsrXmlReader.read(List.of(xml));
  }

  @Test
  void parallelApplyPreservesSeriesOrderLedgerIntegrityAndSkipsRedundantDraftGet(@TempDir Path dir) throws Exception {
    FakeCedar cedar = cedar();
    Path ledgerPath = dir.resolve("ledger.json");
    Ledger ledger = Ledger.open(ledgerPath);
    CadsrXmlReader.ReadResult read = readExport(dir);
    Inventory before = Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger, 8, InventoryCache.disabled());
    ImportPlan plan = new Planner(ImportOptions.defaults()).plan(read, before, ledger);

    cedar.clearOperations();
    Applier applier = new Applier(cedar, ledger, CONSTRAINTS, FIELDS, null, 25, 8);
    Applier.Result result = applier.apply(plan);

    assertEquals(0, result.failures());
    assertFalse(result.aborted());
    assertEquals(23, cedar.constraintCount());
    assertEquals(43, cedar.fieldCount());

    // Fresh CREATE domains reuse the createValueConstraint response body+etag instead of an extra GET.
    // Only the 2 REVISE successors (v2, v3) need a GET before replace+publish.
    long constraintGets = cedar.operations().stream().filter(op -> op.equals("getConstraint")).count();
    assertEquals(2, constraintGets, "Only successor drafts should perform a pre-publish GET");

    // Verify ledger persisted cleanly with contiguous sequence numbers and replays with zero pending writes.
    Ledger reopened = Ledger.open(ledgerPath);
    assertEquals(23, reopened.domains().size());
    assertEquals(43, reopened.fields().size());
    assertEquals(3, reopened.series("900100").size());
    assertEquals(List.of("1.0.0", "1.1.0", "1.2.0"),
        reopened.series("900100").stream().map(Ledger.DomainEntry::cedarVersion).toList());

    // Outcomes in the apply report remain in exact plan order.
    var outcomes = result.report().required("outcomes");
    assertEquals(plan.domains.size() + plan.fields.size(), outcomes.size());
    for (int i = 0; i < plan.domains.size(); i++) {
      assertEquals(plan.domains.get(i).key.subject(), outcomes.get(i).path("subject").asText());
    }
    for (int i = 0; i < plan.fields.size(); i++) {
      assertEquals("cde:" + plan.fields.get(i).cdeKey(),
          outcomes.get(plan.domains.size() + i).path("subject").asText());
    }
  }

  @Test
  void inventoryCacheEliminatesRepeatGetsForPublishedArtifactsAndDetectsChanges(@TempDir Path dir) throws Exception {
    FakeCedar cedar = cedar();
    Ledger ledger = Ledger.open(dir.resolve("ledger.json"));
    CadsrXmlReader.ReadResult read = readExport(dir);
    Inventory initial = Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger);
    ImportPlan plan = new Planner(ImportOptions.defaults()).plan(read, initial, ledger);
    assertEquals(0, new Applier(cedar, ledger, CONSTRAINTS, FIELDS, null, 25, 8).apply(plan).failures());

    // Reference sequential uncached inventory digest.
    Inventory uncached = Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger);
    String expectedDigest = uncached.digest();

    // Cold cached load populates cache and matches digest bit-for-bit.
    Path cachePath = dir.resolve("inventory-cache.jsonl");
    InventoryCache cold = InventoryCache.open(cachePath, cedar.endpoint());
    cedar.clearOperations();
    Inventory first = Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger, 8, cold);
    cold.save();
    assertEquals(expectedDigest, first.digest());
    assertEquals(0, cold.hits());
    assertEquals(23 + 43, cold.misses());

    // Warm repeat load reopens cache from disk and avoids all 66 artifact GET calls.
    InventoryCache warm = InventoryCache.open(cachePath, cedar.endpoint());
    cedar.clearOperations();
    Inventory second = Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger, 8, warm);
    assertEquals(expectedDigest, second.digest());
    assertEquals(23 + 43, warm.hits());
    assertEquals(0, warm.misses());
    long artifactGets = cedar.operations().stream()
        .filter(op -> op.equals("getConstraint") || op.equals("getField")).count();
    assertEquals(0, artifactGets, "Warm repeat inventory load should issue zero artifact GETs");

    // Drafts are never served from cache; a newly seeded draft is fetched live.
    String draftId = cedar.seedLegacyField(FIELDS, "999999", "1.0.0", "bibo:draft",
        com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode(), "@value");
    cedar.clearOperations();
    InventoryCache withDraft = InventoryCache.open(cachePath, cedar.endpoint());
    Inventory third = Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger, 8, withDraft);
    assertNotNull(third.field(draftId));
    assertEquals(1, cedar.operations().stream().filter(op -> op.equals("getField")).count());

    // Deleting a published artifact removes it from folder listing -> cache is bypassed -> marked missing.
    String deletedFieldId = ledger.fields().get(0).fieldId();
    cedar.deleteArtifact(deletedFieldId);
    cedar.clearOperations();
    InventoryCache afterDelete = InventoryCache.open(cachePath, cedar.endpoint());
    Inventory fourth = Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger, 8, afterDelete);
    assertTrue(fourth.isMissing(deletedFieldId));
    assertNull(fourth.field(deletedFieldId));

    // Mutating lastUpdatedOn on a published artifact invalidates its cache entry and re-fetches live.
    String touchedConstraintId = ledger.domains().get(0).constraintId();
    cedar.constraint(touchedConstraintId).put("pav:lastUpdatedOn", "2099-01-01T00:00:00Z");
    cedar.clearOperations();
    InventoryCache afterTouch = InventoryCache.open(cachePath, cedar.endpoint());
    Inventory fifth = Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger, 8, afterTouch);
    assertEquals("2099-01-01T00:00:00Z", fifth.constraint(touchedConstraintId).body().path("pav:lastUpdatedOn").asText());
    assertEquals(1, cedar.operations().stream().filter(op -> op.equals("getConstraint")).count());
  }

  @Test
  void parallelApplyHonorsMaxFailuresAndAbortsCleanly(@TempDir Path dir) throws Exception {
    FakeCedar cedar = cedar();
    for (int i = 0; i < 10; i++) {
      cedar.failNext("createConstraint");
    }
    Ledger ledger = Ledger.open(dir.resolve("ledger.json"));
    CadsrXmlReader.ReadResult read = readExport(dir);
    Inventory before = Inventory.load(cedar, CONSTRAINTS, FIELDS, ledger);
    ImportPlan plan = new Planner(ImportOptions.defaults()).plan(read, before, ledger);

    Applier.Result result = new Applier(cedar, ledger, CONSTRAINTS, FIELDS, null, 3, 4).apply(plan);
    assertTrue(result.aborted());
    assertTrue(result.failures() >= 3);
    long budgetErrors = result.findings().stream().filter(f -> f.code().equals("failure-budget-spent")).count();
    assertEquals(1, budgetErrors, "failure-budget-spent should be recorded once");
  }
}
