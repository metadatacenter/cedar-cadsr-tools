package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The operator procedure end to end through the command line, against an in-memory CEDAR. */
class DirectImportToolTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Map<String, String> ENV = Map.of("TEST_CEDAR_KEY", "synthetic-key");

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();

  private int run(FakeCedar cedar, String... args) {
    return DirectImportTool.run(args, ENV, (url, key, timeout) -> {
      assertEquals("https://resource.example.org", url);
      assertEquals("synthetic-key", key);
      return cedar;
    }, new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
  }

  /** Runs the tool where it must not connect to CEDAR, so any connection fails the test. */
  private int run(String... args) {
    return DirectImportTool.run(args, ENV, (url, key, timeout) -> {
      throw new AssertionError("The run must not connect to CEDAR, but it connected to " + url);
    }, new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
  }

  private static String[] live(Path source, Path work, String mode, String... extra) {
    List<String> args = new ArrayList<>(List.of("--source", source.toString(), "--work-dir", work.toString(),
        "--mode", mode, "--resource-server-url", "https://resource.example.org", "--apikey-env", "TEST_CEDAR_KEY",
        "--constraint-folder", ApplierTest.CONSTRAINTS, "--field-folder", ApplierTest.FIELDS));
    args.addAll(List.of(extra));
    return args.toArray(String[]::new);
  }

  private static JsonNode read(Path file) throws Exception {
    return MAPPER.readTree(Files.readString(file));
  }

  private static Path export(Path dir) throws Exception {
    Path source = dir.resolve("export.xml");
    Files.writeString(source, ApplierTest.sharedExport());
    return source;
  }

  @Test
  void anOfflineDryRunIsDeterministicAndCannotBeApplied(@TempDir Path dir) throws Exception {
    Path source = export(dir);
    Path work = dir.resolve("work");
    String[] args = {"--source", source.toString(), "--work-dir", work.toString(), "--offline"};
    assertEquals(DirectImportTool.OK, run(args));
    String first = Files.readString(work.resolve("plan.json"));
    assertEquals(DirectImportTool.OK, run(args));
    assertEquals(first, Files.readString(work.resolve("plan.json")));
    JsonNode plan = MAPPER.readTree(first);
    assertFalse(plan.at("/inventory/live").asBoolean());
    assertFalse(first.contains(dir.toString()), "The plan contains no local paths");
    assertTrue(Files.exists(work.resolve("crosswalk.json")));
    assertFalse(Files.exists(work.resolve("ledger.json")), "An offline dry run writes no ledger");

    assertEquals(DirectImportTool.USAGE, run("--source", source.toString(), "--work-dir", work.toString(),
        "--offline", "--mode", "apply"));
  }

  @Test
  void changingTheMeaningPolicyRequiresAFreshReview(@TempDir Path dir) throws Exception {
    var domain = Synthetic.enumerated("8610012", "1").pv("01", "Unable", "311").pv("01", "Difficult", "312");
    Path source = dir.resolve("export.xml");
    Files.writeString(source, Synthetic.export(Synthetic.cde("7110011", "1").domain(domain).xml()));
    Path work = dir.resolve("work");
    FakeCedar cedar = ApplierTest.cedar();
    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "dry-run")));
    var strict = read(work.resolve("plan.json"));
    assertEquals("UNCONVERTED", strict.at("/fields/0/action").asText());
    String option = "--separate-code-meanings";
    assertEquals(DirectImportTool.REFUSED, run(cedar, live(source, work, "apply", option,
        "--plan-digest", strict.path("digest").asText())));
    assertEquals(0, cedar.writes());
    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "dry-run", option)));
    var reviewed = read(work.resolve("plan.json"));
    assertTrue(reviewed.at("/options/separateCodeMeanings").asBoolean());
    assertEquals("CREATE_BOUND", reviewed.at("/fields/0/action").asText());
    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "apply", option,
        "--plan-digest", reviewed.path("digest").asText())));
    assertEquals(1, cedar.fieldCount());
  }

  @Test
  void enablingDurationTextRequiresFreshReviewAndReportsTheSavePolicy(@TempDir Path dir) throws Exception {
    var domain = Synthetic.nonEnumerated("2848092", "1", "ISO21090PQTIMEv1.0");
    Path source = dir.resolve("export.xml");
    Files.writeString(source, Synthetic.export(Synthetic.cde("7110012", "1").domain(domain).xml()));
    Path work = dir.resolve("work");
    var cedar = ApplierTest.cedar();
    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "dry-run")));
    var strict = read(work.resolve("plan.json"));
    assertFalse(strict.path("options").has("durationText"));
    assertEquals("UNCONVERTED", strict.at("/fields/0/action").asText());
    assertEquals(DirectImportTool.REFUSED, run(cedar, live(source, work, "apply", "--duration-text",
        "--plan-digest", strict.required("digest").asText())));
    assertEquals(0, cedar.writes());
    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "dry-run", "--duration-text")));
    assertTrue(out.toString(StandardCharsets.UTF_8).contains("does not prevent saving"));
    var reviewed = read(work.resolve("plan.json"));
    assertTrue(reviewed.at("/options/durationText").asBoolean());
    assertEquals("CREATE_BOUND", reviewed.at("/fields/0/action").asText());
    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "apply", "--duration-text",
        "--plan-digest", reviewed.required("digest").asText())));
    assertEquals(1, cedar.fieldCount());
  }

  @Test
  void applyNeedsTheReviewedDigestAndThenReconciles(@TempDir Path dir) throws Exception {
    Path source = export(dir);
    Path work = dir.resolve("work");
    FakeCedar cedar = ApplierTest.cedar();

    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "dry-run")));
    String digest = read(work.resolve("plan.json")).path("digest").asText();
    assertTrue(digest.startsWith("sha256:"));
    assertEquals(0, cedar.writes(), "A dry run writes nothing");

    assertEquals(DirectImportTool.USAGE, run(cedar, live(source, work, "apply")));
    assertEquals(DirectImportTool.REFUSED, run(cedar, live(source, work, "apply", "--plan-digest", "sha256:0")));
    assertEquals(0, cedar.writes(), "A refused apply writes nothing");

    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "apply", "--plan-digest", digest)),
        err.toString(StandardCharsets.UTF_8));
    assertEquals(2, cedar.constraintCount());
    assertEquals(3, cedar.fieldCount());
    assertTrue(read(work.resolve("reconciliation.json")).path("reconciled").asBoolean());
    assertTrue(read(work.resolve("ledger.json")).path("domains").size() > 0);
    assertTrue(Files.exists(work.resolve("rollback.json")));
    assertTrue(Files.list(work).anyMatch(p -> p.getFileName().toString().startsWith("apply-")));

    long writes = cedar.writes();
    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "dry-run")));
    assertEquals(0, read(work.resolve("plan.json")).path("pendingWrites").asInt());
    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "reconcile")));
    assertEquals(writes, cedar.writes());
  }

  @Test
  void aStalePlanIsRefusedAfterCedarChanges(@TempDir Path dir) throws Exception {
    Path source = export(dir);
    Path work = dir.resolve("work");
    FakeCedar cedar = ApplierTest.cedar();
    run(cedar, live(source, work, "dry-run"));
    String digest = read(work.resolve("plan.json")).path("digest").asText();
    cedar.seedLegacyField(ApplierTest.FIELDS, "7500001", "1.0.0", "bibo:published",
        com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode(), "@id");
    long writes = cedar.writes();
    assertEquals(DirectImportTool.REFUSED, run(cedar, live(source, work, "apply", "--plan-digest", digest)));
    assertEquals(writes, cedar.writes());
  }

  @Test
  void missingSettingsAreUsageErrors(@TempDir Path dir) throws Exception {
    Path source = export(dir);
    Path work = dir.resolve("work");
    assertEquals(DirectImportTool.USAGE, run("--work-dir", work.toString()));
    assertEquals(DirectImportTool.USAGE, run("--source", source.toString(), "--work-dir", work.toString(),
        "--mode", "import"));
    assertEquals(DirectImportTool.USAGE, run("--source", source.toString(), "--work-dir", work.toString(),
        "--resource-server-url", "https://resource.example.org", "--constraint-folder", "c", "--field-folder", "f",
        "--apikey-env", "UNSET_VARIABLE"));
  }

  @Test void nativeOptionsRequireOfflineAndExcludeText(@TempDir Path dir) throws Exception {
    Path source = export(dir);
    assertEquals(DirectImportTool.USAGE, run("--offline", "--duration", "--duration-text",
        "--source", source.toString(), "--work-dir", dir.toString()));
    for (String flag : List.of("--temporal-rules", "--boolean")) {
      assertEquals(DirectImportTool.USAGE, run(live(source, dir, "dry-run", flag)));
      assertEquals(DirectImportTool.OK, run("--offline", "--source", source.toString(), "--work-dir", dir.toString(),
          "--separate-code-meanings", flag));
      var options = read(dir.resolve("plan.json")).required("options");
      assertTrue(options.required("separateCodeMeanings").asBoolean());
      assertTrue(options.required(flag.equals("--boolean") ? "nativeBoolean" : "temporalRules").asBoolean());
      assertFalse(options.has("durationText"));
    }
  }

  @Test void nativeDurationAppliesLiveAndReconciles(@TempDir Path dir) throws Exception {
    var domain = Synthetic.nonEnumerated("2848092", "1", "ISO21090PQTIMEv1.0");
    Path source = dir.resolve("export.xml");
    Files.writeString(source, Synthetic.export(Synthetic.cde("7110012", "1").domain(domain).xml()));
    Path work = dir.resolve("work");
    var cedar = ApplierTest.cedar();
    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "dry-run")));
    var baseline = read(work.resolve("plan.json"));
    assertEquals("UNCONVERTED", baseline.at("/fields/0/action").asText());
    assertEquals(DirectImportTool.REFUSED, run(cedar, live(source, work, "apply", "--duration",
        "--plan-digest", baseline.required("digest").asText())));
    assertEquals(0, cedar.writes());

    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "dry-run", "--duration")));
    var reviewed = read(work.resolve("plan.json"));
    assertTrue(reviewed.at("/options/duration").asBoolean());
    assertEquals("CREATE_BOUND", reviewed.at("/fields/0/action").asText());
    assertEquals(DirectImportTool.OK, run(cedar, live(source, work, "apply", "--duration",
        "--plan-digest", reviewed.required("digest").asText())));
    assertEquals(1, cedar.constraints().size());
    assertEquals(1, cedar.fieldCount());
    assertEquals("xsd:duration",
        cedar.constraints().values().iterator().next().at("/_valueConstraints/datatype").asText());
  }
}
