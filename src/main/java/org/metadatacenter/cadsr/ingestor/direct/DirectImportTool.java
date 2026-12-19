package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.DefaultParser;
import org.apache.commons.cli.HelpFormatter;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;
import org.metadatacenter.cadsr.ingestor.direct.apply.Applier;
import org.metadatacenter.cadsr.ingestor.direct.apply.Reconciler;
import org.metadatacenter.cadsr.ingestor.direct.cedar.CedarCallException;
import org.metadatacenter.cadsr.ingestor.direct.cedar.CedarClient;
import org.metadatacenter.cadsr.ingestor.direct.cedar.HttpCedarClient;
import org.metadatacenter.cadsr.ingestor.direct.mapping.ImportOptions;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;
import org.metadatacenter.cadsr.ingestor.direct.plan.InventoryCache;
import org.metadatacenter.cadsr.ingestor.direct.plan.Planner;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;
import org.metadatacenter.cadsr.ingestor.util.CedarServerUtil;
import org.metadatacenter.cadsr.ingestor.util.Constants;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Imports caDSR CDEs directly into CEDAR: each value domain becomes a published standalone value constraint, and
 * each CDE becomes a field bound to the exact revision of its domain. No ontology is produced or loaded, and no
 * terminology service is called.
 *
 * <p>The default mode is a dry run. A dry run reads the local exports, optionally reads the CEDAR inventory, and
 * writes {@code plan.json} and {@code crosswalk.json} to the work directory. An apply run recomputes the plan, refuses
 * to proceed unless its digest equals the reviewed one, writes, and then reconciles. See
 * {@code docs/direct-cadsr-import.md} for the operator procedure.
 */
public final class DirectImportTool {

  public static final int OK = 0;
  public static final int USAGE = 1;
  public static final int REFUSED = 2;
  public static final int APPLY_FAILURES = 3;
  public static final int NOT_RECONCILED = 4;

  public static final String DEFAULT_API_KEY_VARIABLE = "CEDAR_CADSR_ADMIN_USER_API_KEY";

  private static final ObjectMapper PRETTY = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

  /** Creates the CEDAR client. Tests substitute an in-memory implementation. */
  public interface ClientFactory {
    CedarClient create(String resourceServerUrl, String apiKey, Duration timeout);
  }

  private DirectImportTool() {
  }

  public static void main(String[] args) {
    System.exit(run(args, System.getenv(), HttpCedarClient::new, System.out, System.err));
  }

  static Options options() {
    Options options = new Options();
    options.addOption(Option.builder().longOpt("source").hasArg().argName("path")
        .desc("[REQUIRED] A caDSR CDE export: an XML file, a ZIP archive or a directory. Repeatable.").build());
    options.addOption(Option.builder().longOpt("work-dir").hasArg().argName("dir")
        .desc("[REQUIRED] Private directory for the plan, crosswalk, ledger, snapshots and reports.").build());
    options.addOption(Option.builder().longOpt("mode").hasArg().argName("mode")
        .desc("dry-run (default), apply or reconcile.").build());
    options.addOption(Option.builder().longOpt("offline")
        .desc("Dry run from local files only, with no CEDAR request. The plan cannot be applied.").build());
    options.addOption(Option.builder().longOpt("server").hasArg().argName("name")
        .desc("Target CEDAR deployment: local, staging or production.").build());
    options.addOption(Option.builder().longOpt("resource-server-url").hasArg().argName("url")
        .desc("Resource server URL. Specify this option or --server.").build());
    options.addOption(Option.builder().longOpt("apikey-env").hasArg().argName("variable")
        .desc("Environment variable holding the CEDAR API key. Default: " + DEFAULT_API_KEY_VARIABLE + ".").build());
    options.addOption(Option.builder().longOpt("constraint-folder").hasArg().argName("folder")
        .desc("CEDAR folder that holds the value constraints.").build());
    options.addOption(Option.builder().longOpt("field-folder").hasArg().argName("folder")
        .desc("CEDAR folder that holds the generated CDE fields.").build());
    options.addOption(Option.builder().longOpt("plan-digest").hasArg().argName("digest")
        .desc("Apply only if the recomputed plan has this digest, as printed by the dry run.").build());
    options.addOption(Option.builder().longOpt("allow-production")
        .desc("Required for apply against production.").build());
    options.addOption(Option.builder().longOpt("code-namespace").hasArg().argName("iri")
        .desc("Answer identity namespace. Default: " + ImportOptions.DEFAULT_CODE_NAMESPACE).build());
    options.addOption(Option.builder().longOpt("code-source-acronym").hasArg().argName("acronym")
        .desc("Source acronym of explicit coded entries. Default: " + ImportOptions.DEFAULT_CODE_SOURCE_ACRONYM)
        .build());
    options.addOption(Option.builder().longOpt("exclude-retired-codes")
        .desc("Leave permissible values with an end date out of each definition.").build());
    options.addOption(Option.builder().longOpt("separate-code-meanings")
        .desc("Offer distinct, identified current meanings of a repeated code as separate answers on new fields.").build());
    options.addOption(Option.builder().longOpt("boolean")
        .desc("Plan reviewed native Boolean domains offline only.").build());
    options.addOption(Option.builder().longOpt("duration")
        .desc("Map reviewed elapsed-time domain 2848092v1 to native xsd:duration. Excludes --duration-text.").build());
    options.addOption(Option.builder().longOpt("temporal-rules")
        .desc("Plan shared temporal precision and zone rules offline.").build());
    options.addOption(Option.builder().longOpt("duration-text")
        .desc("Trial quantity-and-unit text for new fields of domain 2848092v1. Pattern errors allow saving.").build());
    options.addOption(Option.builder().longOpt("allow-widening")
        .desc("Rebind existing fields even when the new rules accept more answers.").build());
    options.addOption(Option.builder().longOpt("max-failures").hasArg().argName("n")
        .desc("Stop an apply run after this many failed items. Default: 25.").build());
    options.addOption(Option.builder().longOpt("concurrency").hasArg().argName("n")
        .desc("Parallel worker threads for inventory reads and independent writes. Default: 8.").build());
    options.addOption(Option.builder().longOpt("no-inventory-cache")
        .desc("Bypass the local published-artifact inventory cache and fetch every artifact live.").build());
    options.addOption(Option.builder().longOpt("timeout-seconds").hasArg().argName("s")
        .desc("Timeout of each CEDAR request. Default: 60.").build());
    options.addOption(Option.builder().longOpt("help").desc("Print this help.").build());
    return options;
  }

  static int run(String[] args, Map<String, String> env, ClientFactory factory, PrintStream out, PrintStream err) {
    CommandLine line;
    try {
      line = new DefaultParser().parse(options(), args);
    } catch (ParseException e) {
      err.println(e.getMessage());
      usage(err);
      return USAGE;
    }
    if (line.hasOption("help")) {
      usage(out);
      return OK;
    }
    String mode = line.getOptionValue("mode", "dry-run");
    if (!List.of("dry-run", "apply", "reconcile").contains(mode)) {
      err.println("Unknown mode: " + mode);
      return USAGE;
    }
    if (!line.hasOption("source") || !line.hasOption("work-dir")) {
      err.println("--source and --work-dir are required.");
      usage(err);
      return USAGE;
    }
    boolean offline = line.hasOption("offline");
    if (offline && !mode.equals("dry-run")) {
      err.println("--offline is only valid for a dry run.");
      return USAGE;
    }
    try {
      ImportOptions importOptions = importOptions(line);
      if (!offline && (importOptions.temporalRules() || importOptions.nativeBoolean())) {
        throw new IllegalArgumentException("--boolean and --temporal-rules require --offline");
      }
      Path workDir = Path.of(line.getOptionValue("work-dir"));
      Files.createDirectories(workDir);
      List<Path> sources = new ArrayList<>();
      for (String source : line.getOptionValues("source")) {
        sources.add(Path.of(source));
      }
      CadsrXmlReader.ReadResult read = CadsrXmlReader.read(sources);
      Ledger ledger = offline ? Ledger.inMemory() : Ledger.open(workDir.resolve("ledger.json"));
      Planner planner = new Planner(importOptions);

      if (offline) {
        ImportPlan plan = planner.plan(read, Inventory.offline(), ledger);
        writePlan(workDir, plan);
        summarize(out, plan);
        out.println("Offline plan: it cannot be applied. Rerun the dry run with CEDAR access before applying.");
        return OK;
      }

      String constraintFolder = line.getOptionValue("constraint-folder");
      String fieldFolder = line.getOptionValue("field-folder");
      if (constraintFolder == null || fieldFolder == null) {
        err.println("--constraint-folder and --field-folder are required unless --offline is given.");
        return USAGE;
      }
      String url = line.getOptionValue("resource-server-url");
      if (url != null && line.hasOption("server")) {
        err.println("Specify only one of --server and --resource-server-url.");
        return USAGE;
      }
      if (url == null) {
        if (!line.hasOption("server")) {
          err.println("--server or --resource-server-url is required unless --offline is given.");
          return USAGE;
        }
        Constants.CedarServer server = CedarServerUtil.toCedarServerFromServerName(line.getOptionValue("server"));
        url = CedarServerUtil.getResourceServerUrl(server);
      }
      boolean production = isProduction(url);
      String keyVariable = line.getOptionValue("apikey-env", DEFAULT_API_KEY_VARIABLE);
      String apiKey = env.get(keyVariable);
      if (apiKey == null || apiKey.isBlank()) {
        err.println("The environment variable " + keyVariable + " holds no API key.");
        return USAGE;
      }
      Duration timeout = Duration.ofSeconds(Long.parseLong(line.getOptionValue("timeout-seconds", "60")));
      int concurrency = Integer.parseInt(line.getOptionValue("concurrency", "8"));
      if (concurrency < 1) {
        throw new IllegalArgumentException("--concurrency must be at least 1");
      }
      CedarClient client = factory.create(url, apiKey, timeout);
      InventoryCache cache = line.hasOption("no-inventory-cache")
          ? InventoryCache.disabled()
          : InventoryCache.open(workDir.resolve("inventory-cache.jsonl"), client.endpoint());

      Inventory inventory = Inventory.load(client, constraintFolder, fieldFolder, ledger, concurrency, cache);
      cache.save();
      ImportPlan plan = planner.plan(read, inventory, ledger);

      if (mode.equals("dry-run")) {
        writePlan(workDir, plan);
        summarize(out, plan);
        return OK;
      }
      if (mode.equals("reconcile")) {
        return reconcile(workDir, plan, inventory, ledger, out);
      }

      // Apply.
      if (production && !line.hasOption("allow-production")) {
        err.println("Refusing to write to production without --allow-production.");
        return REFUSED;
      }
      String expected = line.getOptionValue("plan-digest");
      if (expected == null) {
        err.println("--plan-digest is required for apply. Run the dry run and review plan.json first.");
        return USAGE;
      }
      if (!expected.equals(plan.digest())) {
        writePlan(workDir, plan);
        err.println("Refusing to apply: the recomputed plan digest " + plan.digest() + " differs from "
            + expected + ". The sources, options, ledger or CEDAR changed since the dry run. Review the new "
            + "plan.json and apply with its digest.");
        return REFUSED;
      }
      int maxFailures = Integer.parseInt(line.getOptionValue("max-failures", "25"));
      Applier applier = new Applier(client, ledger, constraintFolder, fieldFolder, workDir.resolve("snapshots"),
          maxFailures, concurrency);
      Applier.Result result = applier.apply(plan);
      write(workDir.resolve("apply-" + plan.digest().substring("sha256:".length(), 23) + ".json"), result.report());
      out.println("Applied plan " + plan.digest() + ": " + result.writes() + " writes, " + result.failures()
          + " failures" + (result.aborted() ? ", aborted" : "") + ".");

      Inventory after = Inventory.load(client, constraintFolder, fieldFolder, ledger, concurrency, cache);
      cache.save();
      ImportPlan check = planner.plan(read, after, ledger);
      int status = reconcile(workDir, check, after, ledger, out);
      return result.failures() > 0 ? APPLY_FAILURES : status;
    } catch (IllegalArgumentException e) {
      err.println(e.getMessage());
      return USAGE;
    } catch (CedarCallException e) {
      err.println("CEDAR request failed: " + e.getMessage());
      return REFUSED;
    } catch (IOException | UncheckedIOException e) {
      err.println("I/O failure: " + e.getMessage());
      return REFUSED;
    }
  }

  private static ImportOptions importOptions(CommandLine line) {
    return new ImportOptions(
        line.getOptionValue("code-namespace", ImportOptions.DEFAULT_CODE_NAMESPACE),
        line.getOptionValue("code-source-acronym", ImportOptions.DEFAULT_CODE_SOURCE_ACRONYM),
        !line.hasOption("exclude-retired-codes"),
        line.hasOption("allow-widening"),
        1000, line.hasOption("separate-code-meanings"), line.hasOption("duration-text"),
        line.hasOption("duration"), line.hasOption("temporal-rules"), line.hasOption("boolean"));
  }

  static boolean isProduction(String url) {
    String host = java.net.URI.create(url).getHost();
    String production = java.net.URI.create(Constants.PRODUCTION_RESOURCE_SERVER_URL).getHost();
    return host != null && production.equalsIgnoreCase(host.endsWith(".") ? host.substring(0, host.length() - 1) : host);
  }

  private static int reconcile(Path workDir, ImportPlan plan, Inventory inventory, Ledger ledger, PrintStream out)
      throws IOException {
    JsonNode reconciliation = Reconciler.reconcile(plan, inventory, ledger);
    write(workDir.resolve("reconciliation.json"), reconciliation);
    write(workDir.resolve("rollback.json"), Reconciler.rollback(ledger));
    boolean complete = reconciliation.path("complete").asBoolean();
    out.println("Conversion " + (complete ? "complete" : "incomplete") + ", "
        + plan.pendingWrites() + " pending writes, " + reconciliation.path("unconverted").size()
        + " retained or unconverted CDEs. Details in reconciliation.json.");
    return complete ? OK : NOT_RECONCILED;
  }

  private static void writePlan(Path workDir, ImportPlan plan) throws IOException {
    write(workDir.resolve("plan.json"), plan.toJson());
    write(workDir.resolve("crosswalk.json"), plan.crosswalk());
  }

  private static void summarize(PrintStream out, ImportPlan plan) {
    out.println("Plan digest: " + plan.digest());
    out.println("Inventory: " + (plan.liveInventory ? plan.inventoryDigest : "offline"));
    out.println("Pending writes: " + plan.pendingWrites());
    out.println("Statistics: " + plan.statistics);
    if (plan.options.durationText()) {
      out.println("Duration text is experimental. The pattern flags malformed answers but does not prevent saving.");
    }
    long errors = plan.findings.stream().filter(f -> f.severity() == Finding.Severity.ERROR).count();
    long warnings = plan.findings.stream().filter(f -> f.severity() == Finding.Severity.WARNING).count();
    out.println("Findings: " + errors + " errors, " + warnings + " warnings. Details in plan.json.");
  }

  private static void write(Path file, JsonNode node) throws IOException {
    Files.writeString(file, PRETTY.writeValueAsString(node) + "\n");
  }

  private static void usage(PrintStream stream) {
    HelpFormatter formatter = new HelpFormatter();
    java.io.PrintWriter writer = new java.io.PrintWriter(stream, false, StandardCharsets.UTF_8);
    formatter.printHelp(writer, 110, "cedar-cadsr-direct-import", null, options(), 2, 2, null, true);
    writer.flush();
  }
}
