package org.metadatacenter.cadsr.ingestor.direct.apply;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.direct.cedar.CedarCallException;
import org.metadatacenter.cadsr.ingestor.direct.cedar.CedarClient;
import org.metadatacenter.cadsr.ingestor.direct.cedar.CedarClient.Versioned;
import org.metadatacenter.cadsr.ingestor.direct.mapping.Canonical;
import org.metadatacenter.cadsr.ingestor.direct.mapping.RuleComparator;
import org.metadatacenter.cadsr.ingestor.direct.mapping.TemporalFields;
import org.metadatacenter.cadsr.ingestor.direct.mapping.YamlEmitter;
import org.metadatacenter.cadsr.ingestor.direct.model.ConstraintKind;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainKey;
import org.metadatacenter.cadsr.ingestor.direct.model.DomainMapping;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.DomainPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.ImportPlan.FieldPlan;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger.DomainEntry;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger.FieldEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Executes an {@link ImportPlan} against CEDAR. Definitions are written first, in key order so that a domain's
 * versions form one series, and fields afterwards. The ledger is saved after every successful write, and every
 * write is verified by reading the stored result back. A failure stops only the affected domain or field; its
 * existing field stays as it was. The run aborts once the failure budget is spent.
 *
 * <p>The applier never deletes, never detaches a binding and never writes to a published revision. A published
 * field gains a successor revision; templates and recorded answers that use the earlier revision are untouched.
 */
public final class Applier {

  private static final Logger logger = LoggerFactory.getLogger(Applier.class);
  private static final JsonNodeFactory F = JsonNodeFactory.instance;
  private static final ObjectMapper PRETTY = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

  /** The {@code _valueConstraints} keys that hold rules. They are removed from a field before it is bound. */
  public static final Set<String> FIELD_RULE_KEYS = Set.of(
      "classes", "ontologies", "valueSets", "branches", "literals", "actions", "exclusions",
      "minLength", "maxLength", "regex", "numberType", "unitOfMeasure", "decimalPlace", "minValue", "maxValue",
      "durationType", "coarsestGranularity", "finestGranularity", "temporalGranularity", "timezoneEnabled",
      "temporalType", "values", "exclude", "datatype");

  public static final String BOUND_MODEL_VERSION = "1.7.0";

  private record Target(String id, String version) {
  }

  private record Indexed<T>(int index, T item) {
  }

  private final CedarClient client;
  private final Ledger ledger;
  private final String constraintFolderId;
  private final String fieldFolderId;
  /** Where fields bound in place are snapshotted first, or null to take no snapshots. */
  private final @Nullable Path snapshotDirectory;
  private final int maxFailures;
  private final int concurrency;

  private final Object bookkeepingLock = new Object();
  private final List<Finding> findings = new ArrayList<>();
  private final Map<DomainKey, Target> targets = new ConcurrentHashMap<>();
  private final AtomicInteger writes = new AtomicInteger();
  private final AtomicInteger failures = new AtomicInteger();
  private final AtomicBoolean aborted = new AtomicBoolean();

  public Applier(CedarClient client, Ledger ledger, String constraintFolderId, String fieldFolderId,
                 @Nullable Path snapshotDirectory, int maxFailures) {
    this(client, ledger, constraintFolderId, fieldFolderId, snapshotDirectory, maxFailures, 1);
  }

  public Applier(CedarClient client, Ledger ledger, String constraintFolderId, String fieldFolderId,
                 @Nullable Path snapshotDirectory, int maxFailures, int concurrency) {
    if (concurrency < 1) {
      throw new IllegalArgumentException("Concurrency must be at least 1: " + concurrency);
    }
    this.client = Objects.requireNonNull(client);
    this.ledger = Objects.requireNonNull(ledger);
    this.constraintFolderId = Objects.requireNonNull(constraintFolderId);
    this.fieldFolderId = Objects.requireNonNull(fieldFolderId);
    this.snapshotDirectory = snapshotDirectory;
    this.maxFailures = maxFailures;
    this.concurrency = concurrency;
  }

  /** The outcome of an apply run. */
  public record Result(int writes, int failures, boolean aborted, List<Finding> findings, ObjectNode report) {
  }

  public Result apply(ImportPlan plan) {
    if (plan.destination != null && !plan.destination.equals(
        Inventory.Destination.of(client, constraintFolderId, fieldFolderId))) {
      throw new IllegalArgumentException("The resource server or target folders differ from the reviewed plan");
    }
    if (!plan.liveInventory) {
      throw new IllegalArgumentException("A plan computed without a CEDAR inventory cannot be applied");
    }
    ObjectNode[] domainOutcomes = new ObjectNode[plan.domains.size()];
    ObjectNode[] fieldOutcomes = new ObjectNode[plan.fields.size()];

    if (concurrency <= 1) {
      for (int i = 0; i < plan.domains.size(); i++) {
        if (aborted.get()) {
          break;
        }
        domainOutcomes[i] = applyDomain(plan.domains.get(i));
      }
      for (int i = 0; i < plan.fields.size(); i++) {
        if (aborted.get()) {
          break;
        }
        fieldOutcomes[i] = applyField(plan, plan.fields.get(i));
      }
    } else {
      Map<String, List<Indexed<DomainPlan>>> domainGroups = new LinkedHashMap<>();
      for (int i = 0; i < plan.domains.size(); i++) {
        DomainPlan domain = plan.domains.get(i);
        domainGroups.computeIfAbsent(domain.key.publicId(), ignored -> new ArrayList<>())
            .add(new Indexed<>(i, domain));
      }
      runGroups(domainGroups.values(), group -> {
        for (Indexed<DomainPlan> entry : group) {
          if (aborted.get()) {
            return;
          }
          domainOutcomes[entry.index()] = applyDomain(entry.item());
        }
      });

      if (!aborted.get()) {
        Map<String, List<Indexed<FieldPlan>>> fieldGroups = new LinkedHashMap<>();
        for (int i = 0; i < plan.fields.size(); i++) {
          FieldPlan field = plan.fields.get(i);
          fieldGroups.computeIfAbsent(field.cdePublicId, ignored -> new ArrayList<>())
              .add(new Indexed<>(i, field));
        }
        runGroups(fieldGroups.values(), group -> {
          for (Indexed<FieldPlan> entry : group) {
            if (aborted.get()) {
              return;
            }
            fieldOutcomes[entry.index()] = applyField(plan, entry.item());
          }
        });
      }
    }

    try {
      ledger.checkpoint();
    } catch (IOException e) {
      throw new UncheckedIOException("Could not checkpoint the import. Keep the ledger and its pending file.", e);
    }
    ArrayNode outcomes = F.arrayNode();
    for (ObjectNode node : domainOutcomes) {
      if (node != null) {
        outcomes.add(node);
      }
    }
    for (ObjectNode node : fieldOutcomes) {
      if (node != null) {
        outcomes.add(node);
      }
    }
    List<Finding> finalFindings;
    synchronized (bookkeepingLock) {
      finalFindings = List.copyOf(findings);
    }
    ObjectNode report = F.objectNode();
    report.put("format", "cadsr-direct-apply/1");
    report.put("planDigest", plan.digest());
    report.put("writes", writes.get());
    report.put("failures", failures.get());
    report.put("aborted", aborted.get());
    report.set("outcomes", outcomes);
    ArrayNode findingArray = report.putArray("findings");
    finalFindings.forEach(f -> findingArray.add(f.toJson()));
    return new Result(writes.get(), failures.get(), aborted.get(), finalFindings, report);
  }

  private <T> void runGroups(java.util.Collection<List<Indexed<T>>> groups,
                             java.util.function.Consumer<List<Indexed<T>>> runner) {
    if (groups.isEmpty()) {
      return;
    }
    int workers = Math.min(concurrency, groups.size());
    ExecutorService pool = Executors.newFixedThreadPool(workers, runnable -> {
      Thread t = new Thread(runnable, "cadsr-apply");
      t.setDaemon(true);
      return t;
    });
    try {
      List<Future<?>> futures = new ArrayList<>(groups.size());
      for (List<Indexed<T>> group : groups) {
        futures.add(pool.submit(() -> runner.accept(group)));
      }
      for (Future<?> future : futures) {
        try {
          future.get();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          aborted.set(true);
          futures.forEach(f -> f.cancel(true));
          throw new IllegalStateException("Interrupted while applying import plan", e);
        } catch (ExecutionException e) {
          aborted.set(true);
          futures.forEach(f -> f.cancel(true));
          Throwable cause = e.getCause();
          if (cause instanceof RuntimeException runtime) {
            throw runtime;
          }
          if (cause instanceof Error error) {
            throw error;
          }
          throw new RuntimeException(cause);
        }
      }
    } finally {
      pool.shutdownNow();
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Definitions

  private ObjectNode applyDomain(DomainPlan domain) {
    String subject = domain.key.subject();
    try {
      return switch (domain.action) {
        case REUSE -> {
          String targetId = Objects.requireNonNull(domain.targetId, "A reused domain names its revision");
          String targetVersion = Objects.requireNonNull(domain.targetVersion, "A reused domain names its version");
          if (domain.recovered && domain.mapping.hasCodeCollisions()) {
            // Recovery establishes a baseline for subsequent imports, never a historical answer mapping.
            ledger.putDomain(new DomainEntry(domain.key.publicId(), domain.key.version(), domain.mapping.mappedDigest(),
                targetId, targetVersion, "published", domain.predecessorId, domain.mapping.collisionDigest()),
                "code-history-recovered");
          }
          targets.put(domain.key, new Target(targetId, targetVersion));
          yield outcome(subject, "REUSE", "unchanged", targetId, targetVersion, null);
        }
        case CREATE -> create(domain);
        case REVISE -> revise(domain);
        case PUBLISH_DRAFT -> publishDraft(domain,
            Objects.requireNonNull(domain.draftId, "A draft to publish is named"), domain.predecessorId, null);
        case NONE -> outcome(subject, "NONE", "skipped", null, null, domain.reasonCode);
      };
    } catch (CedarCallException | VerificationException e) {
      // Both exceptions are always constructed with a message.
      return fail(subject, domain.action.name(), "domain-write-failed",
          Objects.toString(e.getMessage(), e.getClass().getSimpleName()));
    } catch (IOException e) {
      throw new UncheckedIOException("The ledger could not be saved; stop and inspect it before retrying", e);
    }
  }

  private ObjectNode create(DomainPlan domain) throws CedarCallException, IOException, VerificationException {
    DomainMapping mapping = domain.mapping;
    ObjectNode yaml = F.objectNode();
    yaml.put("type", "value-constraint");
    yaml.put("name", mapping.name());
    yaml.put("description", mapping.description());
    yaml.setAll(mapping.mappedRules().deepCopy());
    Versioned draft = client.createValueConstraint(constraintFolderId, YamlEmitter.write(yaml));
    writes.incrementAndGet();
    String id = draft.id();
    if (id == null) {
      throw new VerificationException("The create response carried no identity.");
    }
    ledger.putDomain(entry(domain, id, "draft", null), "constraint-draft-created");
    return publishDraft(domain, id, null, draft);
  }

  private ObjectNode revise(DomainPlan domain) throws CedarCallException, IOException, VerificationException {
    String predecessor = domain.predecessorId;
    if (predecessor == null && domain.predecessorKey != null) {
      Target planned = targets.get(domain.predecessorKey);
      predecessor = planned == null ? null : planned.id();
    }
    if (predecessor == null) {
      throw new VerificationException("The predecessor revision " + domain.predecessorKey
          + " was not published in this run.");
    }
    String draftId = client.createDraftSuccessor(predecessor, newVersion(domain), constraintFolderId);
    writes.incrementAndGet();
    ledger.putDomain(entry(domain, draftId, "draft", predecessor), "constraint-successor-created");
    return publishDraft(domain, draftId, predecessor, null);
  }

  private ObjectNode publishDraft(DomainPlan domain, String draftId, @Nullable String predecessor,
                                  @Nullable Versioned prefetched)
      throws CedarCallException, IOException, VerificationException {
    DomainMapping mapping = domain.mapping;
    String digest = mapping.mappedDigest();
    String newVersion = newVersion(domain);
    Versioned draft = prefetched != null && prefetched.etag() != null && prefetched.body() != null
        && !prefetched.body().path("_valueConstraints").isMissingNode()
        ? prefetched : client.getValueConstraint(draftId);
    String status = draft.body().path("bibo:status").asText();
    if (Inventory.PUBLISHED.equals(status)) {
      throw new VerificationException("Revision " + draftId + " is already published; it cannot be rewritten.");
    }
    if (!digest.equals(Canonical.ruleDigest(draft.body().get("_valueConstraints")))
        || !mapping.name().equals(draft.body().path("schema:name").asText())) {
      ObjectNode body = draft.body().deepCopy();
      body.put("schema:name", mapping.name());
      body.put("schema:description", mapping.description());
      body.set("_valueConstraints", mapping.mappedRules().deepCopy());
      draft = client.replaceValueConstraint(draftId, body, draft.etag());
      writes.incrementAndGet();
      if (draft.etag() == null || draft.body().path("_valueConstraints").isMissingNode()) {
        draft = client.getValueConstraint(draftId);
      }
    }
    String stored = Canonical.ruleDigest(draft.body().get("_valueConstraints"));
    if (!digest.equals(stored)) {
      throw new VerificationException("Draft " + draftId + " stores rule digest " + stored + ", not "
          + digest + ". It is left unpublished.");
    }
    Versioned published = client.publishValueConstraint(draftId, newVersion, draft.etag());
    writes.incrementAndGet();
    JsonNode body = published.body();
    if (!Inventory.PUBLISHED.equals(body.path("bibo:status").asText())
        || !newVersion.equals(body.path("pav:version").asText())
        || !digest.equals(Canonical.ruleDigest(body.get("_valueConstraints")))) {
      throw new VerificationException("Revision " + draftId + " did not read back as published version "
          + newVersion + " with the planned rules.");
    }
    ledger.putDomain(new DomainEntry(domain.key.publicId(), domain.key.version(), digest, draftId,
        newVersion, "published", predecessor, domain.mapping.collisionDigest()), "constraint-published");
    targets.put(domain.key, new Target(draftId, newVersion));
    return outcome(domain.key.subject(), domain.action.name(), "published", draftId, newVersion, null);
  }

  private static DomainEntry entry(DomainPlan domain, String id, String status, @Nullable String predecessor) {
    return new DomainEntry(domain.key.publicId(), domain.key.version(), domain.mapping.mappedDigest(), id,
        domain.newVersion, status, predecessor, domain.mapping.collisionDigest());
  }

  // A domain the plan creates, revises, publishes or binds to is always mapped, with a version to publish.

  private static String newVersion(DomainPlan domain) {
    return Objects.requireNonNull(domain.newVersion, "A domain to publish has a new version");
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Fields

  private ObjectNode applyField(ImportPlan plan, FieldPlan field) {
    String subject = "cde:" + field.cdeKey();
    if (!field.writes()) {
      return outcome(subject, field.action.name(), field.action == ImportPlan.FieldAction.ALREADY_BOUND ? "unchanged"
          : "skipped", field.existingId, field.existingVersion, field.reasonCode);
    }
    DomainKey domainKey = field.domainKey;
    Target target = domainKey == null ? null : targets.get(domainKey);
    DomainPlan domain = domainKey == null ? null : plan.domain(domainKey);
    if (target == null || domain == null) {
      String detail = "Value domain " + field.domainKey + " was not published in this run. "
          + (field.existingId == null ? "No field was created." : "Field " + field.existingId + " is retained.");
      addFinding(Finding.error("domain-not-available", subject, detail));
      return outcome(subject, field.action.name(), "skipped", field.existingId, field.existingVersion,
          "domain-not-available");
    }
    DomainMapping mapping = domain.mapping;
    try {
      return switch (field.action) {
        case CREATE_BOUND -> createBound(field, target, mapping);
        case UPDATE_DRAFT -> {
          String existingId = existingId(field);
          yield bindDraft(field, existingId, target, mapping, existingId, field.existingVersion, true);
        }
        case SUCCESSOR_AND_BIND -> {
          String existingId = existingId(field);
          String draftId = client.createDraftSuccessor(existingId,
              Objects.requireNonNull(field.publishVersion, "A successor field has a version to publish"),
              fieldFolderId);
          writes.incrementAndGet();
          ledger.putField(fieldEntry(field, draftId, field.publishVersion, "created", target, existingId,
              field.existingVersion, null), "field-successor-created");
          yield bindDraft(field, draftId, target, mapping, existingId, field.existingVersion, false);
        }
        case PUBLISH_BOUND_DRAFT -> {
          // Resumes a field whose creation was interrupted: complete its metadata if needed, then publish.
          String existingId = existingId(field);
          Versioned draft = completeMetadata(field, existingId, client.getField(existingId));
          ObjectNode result = publishAndVerify(field, existingId, draft.etag(), target, mapping, null, null, null);
          attachCategories(field, existingId);
          yield result;
        }
        default -> throw new IllegalStateException("Unexpected field action " + field.action);
      };
    } catch (CedarCallException | VerificationException e) {
      return fail(subject, field.action.name(), "field-write-failed", e.getMessage()
          + (field.existingId == null ? "" : " Field " + field.existingId + " is retained."));
    } catch (IOException e) {
      throw new UncheckedIOException("The ledger could not be saved; stop and inspect it before retrying", e);
    }
  }

  private ObjectNode createBound(FieldPlan field, Target target, DomainMapping mapping)
      throws CedarCallException, IOException, VerificationException {
    ObjectNode yaml = F.objectNode();
    yaml.put("type", field.fieldType);
    yaml.put("name", field.name);
    yaml.put("description", field.description);
    // Only legacy definitions leave precision and zone settings on the field.
    if (field.fieldUi != null) {
      if (field.fieldUi.has(TemporalFields.UI_GRANULARITY)) {
        yaml.set("granularity", field.fieldUi.required(TemporalFields.UI_GRANULARITY));
      }
      if (field.fieldUi.has(TemporalFields.UI_TIME_FORMAT)) {
        yaml.set("inputTimeFormat", field.fieldUi.required(TemporalFields.UI_TIME_FORMAT));
      }
      if (field.fieldUi.has(TemporalFields.UI_TIMEZONE)) {
        yaml.set("timezoneEnabled", field.fieldUi.required(TemporalFields.UI_TIMEZONE));
      }
    }
    ObjectNode constraint = yaml.putObject("constraint");
    constraint.put("id", target.id());
    constraint.put("version", target.version());
    Versioned created = client.createField(fieldFolderId, YamlEmitter.write(yaml));
    writes.incrementAndGet();
    String id = created.id();
    if (id == null) {
      throw new VerificationException("The field create response carried no identity.");
    }
    ledger.putField(fieldEntry(field, id, created.body().path("pav:version").asText(null), "created", target, null,
        null, null), "field-created");
    if (created.etag() == null) {
      created = client.getField(id);
    }
    Versioned completed = completeMetadata(field, id, created);
    ObjectNode result = publishAndVerify(field, id, completed.etag(), target, mapping, null, null, null);
    attachCategories(field, id);
    return result;
  }

  /**
   * Writes the CDE metadata the minimal YAML create cannot carry: the CDE public ID as {@code schema:identifier},
   * which later runs use to find the field, and the question texts as preferred and alternate labels.
   */
  private Versioned completeMetadata(FieldPlan field, String id, Versioned current) throws CedarCallException {
    ObjectNode body = current.body().deepCopy();
    boolean changed = false;
    if (!field.cdePublicId.equals(body.path("schema:identifier").asText(null))) {
      body.put("schema:identifier", field.cdePublicId);
      changed = true;
    }
    if (field.preferredQuestion != null
        && !field.preferredQuestion.equals(body.path("skos:prefLabel").asText(null))) {
      body.put("skos:prefLabel", field.preferredQuestion);
      changed = true;
    }
    if (!field.alternateQuestions.isEmpty() && !body.has("skos:altLabel")) {
      ArrayNode alternates = body.putArray("skos:altLabel");
      field.alternateQuestions.forEach(alternates::add);
      changed = true;
    }
    if (field.fieldUi != null) {
      // Presentation of a temporal field: only keys the field does not state yet, so local choices survive a resume.
      JsonNode existing = body.get(TemporalFields.UI);
      ObjectNode ui = existing instanceof ObjectNode object ? object : body.putObject(TemporalFields.UI);
      var keys = field.fieldUi.fields();
      while (keys.hasNext()) {
        var entry = keys.next();
        if (!ui.has(entry.getKey())) {
          ui.set(entry.getKey(), entry.getValue().deepCopy());
          changed = true;
        }
      }
    }
    if (!changed) {
      return current;
    }
    Versioned completed = client.replaceField(id, body, current.etag());
    writes.incrementAndGet();
    return completed.etag() == null ? client.getField(id) : completed;
  }

  private void attachCategories(FieldPlan field, String id) {
    if (field.cedarCategoryIds.isEmpty()) {
      return;
    }
    try {
      client.attachCategories(id, field.cedarCategoryIds);
      writes.incrementAndGet();
    } catch (CedarCallException e) {
      addFinding(Finding.warning("category-attach-failed", "cde:" + field.cdeKey(),
          "Field " + id + " is bound and published, but its categories were not attached: " + e.getMessage()));
    }
  }

  private ObjectNode bindDraft(FieldPlan field, String draftId, Target target, DomainMapping mapping,
                               String predecessorId, @Nullable String predecessorVersion, boolean inPlace)
      throws CedarCallException, IOException, VerificationException {
    Versioned draft = client.getField(draftId);
    if (Inventory.PUBLISHED.equals(draft.body().path("bibo:status").asText())) {
      throw new VerificationException("Field " + draftId + " is published and cannot be rebound in place.");
    }
    requirePlannedRules(field, draftId, draft.body().get("_valueConstraints"), mapping);
    String snapshot = inPlace ? snapshot(field, draft.body()) : null;
    ObjectNode body = bind(draft.body(), target.id(), target.version());
    Versioned bound = client.replaceField(draftId, body, draft.etag());
    writes.incrementAndGet();
    if (bound.etag() == null) {
      bound = client.getField(draftId);
    }
    ledger.putField(fieldEntry(field, draftId, bound.body().path("pav:version").asText(null), "bound", target,
        inPlace ? null : predecessorId, inPlace ? null : predecessorVersion, snapshot), "field-bound");
    return publishAndVerify(field, draftId, bound.etag(), target, mapping, inPlace ? null : predecessorId,
        inPlace ? null : predecessorVersion, snapshot);
  }

  /**
   * Refuses to bind a draft whose rules need review or no longer compare as the plan states. A draft can be edited
   * after the inventory was read. The entity tag then protects the rules checked here until they are replaced.
   */
  private static void requirePlannedRules(FieldPlan field, String draftId, @Nullable JsonNode current,
                                          DomainMapping mapping) throws VerificationException {
    List<String> review = RuleComparator.reviewReasons(current, mapping);
    if (!review.isEmpty()) {
      throw new VerificationException("Field " + draftId + " needs review before binding. " + String.join(" ", review));
    }
    String verdict = RuleComparator.compare(current, mapping).verdict().name();
    if (!verdict.equals(field.comparison)) {
      throw new VerificationException("The rules of field " + draftId + " changed after planning. They compare as "
          + verdict + ", and the plan states " + field.comparison + ".");
    }
  }

  private ObjectNode publishAndVerify(FieldPlan field, String id, @Nullable String etag, Target target,
                                      DomainMapping mapping, @Nullable String predecessorId,
                                      @Nullable String predecessorVersion, @Nullable String snapshot)
      throws CedarCallException, IOException, VerificationException {
    Versioned stored;
    if (field.publishVersion != null) {
      stored = client.publishField(id, field.publishVersion, etag);
      writes.incrementAndGet();
    } else {
      stored = client.getField(id);
    }
    JsonNode body = stored.body();
    List<String> problems = new ArrayList<>();
    if (!target.id().equals(body.path("_valueConstraintRef").path("id").asText(null))
        || !target.version().equals(body.path("_valueConstraintRef").path("version").asText(null))) {
      problems.add("The stored binding is " + body.path("_valueConstraintRef") + ".");
    }
    problems.addAll(RuleComparator.verifyProjection(body.get("_valueConstraints"), mapping));
    problems.addAll(familyProblems(body, mapping));
    String version = body.path("pav:version").asText(null);
    if (field.publishVersion != null && !Inventory.PUBLISHED.equals(body.path("bibo:status").asText())) {
      problems.add("The field did not read back as published.");
    }
    String stage = problems.isEmpty() ? "verified" : "verification-failed";
    ledger.putField(fieldEntry(field, id, version, stage, target, predecessorId, predecessorVersion, snapshot),
        "field-" + stage);
    if (!problems.isEmpty()) {
      throw new VerificationException("Field " + id + " failed verification: " + problems);
    }
    return outcome("cde:" + field.cdeKey(), field.action.name(), "bound", id, version, null);
  }

  /**
   * Checks that a stored bound field belongs to the family of its definition. A temporal definition binds only to a
   * temporal field whose granularity its type can show. Any other definition binds only to a field without temporal
   * traits.
   */
  public static List<String> familyProblems(JsonNode body, DomainMapping mapping) {
    List<String> problems = new ArrayList<>();
    String durationProblem = TemporalFields.durationProblem(body, mapping);
    if (durationProblem != null) problems.add(durationProblem);
    if (mapping.kind() == ConstraintKind.TEMPORAL) {
      String profileProblem = TemporalFields.profileProblem(body, mapping);
      if (profileProblem != null) problems.add(profileProblem);
      if (!TemporalFields.isTemporalField(body)) {
        problems.add("The bound field is not a temporal field: " + body.path(TemporalFields.UI) + ".");
      }
      String clockProblem = TemporalFields.clockProblem(body, mapping);
      if (clockProblem != null) problems.add(clockProblem);
      String type = mapping.mappedRules().path("datatype").asText();
      String granularity = TemporalFields.effective(body, TemporalFields.UI_GRANULARITY).asText(null);
      if (granularity != null && !TemporalFields.allowsGranularity(type, granularity)) {
        problems.add("The field shows granularity " + granularity + ", which a " + type + " field cannot show.");
      }
    } else if (TemporalFields.hasTemporalTrait(body)) {
      problems.add("The bound field presents temporal answers, but its definition is "
          + Objects.requireNonNull(mapping.kind(), "A mapped domain has a kind").name().toLowerCase(Locale.ROOT)
          + ".");
    }
    return problems;
  }

  /**
   * A copy of a field with the exact binding added and its inline rule keys removed. Local flags such as
   * {@code requiredValue}, {@code multipleChoice} and {@code defaultValue} stay, and so does the presentation in
   * {@code _ui}, including the granularity, clock and time-zone switch of a temporal field. The server inserts the
   * verified effective rules of the bound revision.
   */
  public static ObjectNode bind(JsonNode field, String constraintId, String constraintVersion) {
    ObjectNode body = field.deepCopy();
    ObjectNode reference = body.putObject("_valueConstraintRef");
    reference.put("id", constraintId);
    reference.put("version", constraintVersion);
    JsonNode constraints = body.get("_valueConstraints");
    if (constraints instanceof ObjectNode object) {
      FIELD_RULE_KEYS.forEach(object::remove);
    } else {
      body.putObject("_valueConstraints");
    }
    body.put("schema:schemaVersion", BOUND_MODEL_VERSION);
    return body;
  }

  private @Nullable String snapshot(FieldPlan field, JsonNode original) throws IOException {
    if (snapshotDirectory == null) {
      return null;
    }
    Files.createDirectories(snapshotDirectory);
    String name = "field-" + field.cdeKey().replaceAll("[^A-Za-z0-9._-]", "_") + "-"
        + Canonical.sha256(Canonical.text(original)).substring(0, 12) + ".json";
    Path file = snapshotDirectory.resolve(name);
    if (!Files.exists(file)) {
      Files.writeString(file, PRETTY.writeValueAsString(original));
    }
    return name;
  }

  private static FieldEntry fieldEntry(FieldPlan field, String id, @Nullable String version, String stage,
                                       Target target, @Nullable String predecessorId,
                                       @Nullable String predecessorVersion, @Nullable String snapshot) {
    return new FieldEntry(field.cdePublicId, field.cdeVersion, id, version, stage, target.id(), target.version(),
        predecessorId, predecessorVersion, snapshot);
  }

  /** The field an update, successor or resumed publication starts from. The plan names it for these actions. */
  private static String existingId(FieldPlan field) {
    return Objects.requireNonNull(field.existingId, "The plan names the existing field");
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Bookkeeping

  private void addFinding(Finding finding) {
    synchronized (bookkeepingLock) {
      findings.add(finding);
    }
  }

  private ObjectNode outcome(String subject, String action, String result, @Nullable String id,
                             @Nullable String version, @Nullable String detail) {
    ObjectNode n = F.objectNode();
    n.put("action", action);
    n.put("detail", detail);
    n.put("id", id);
    n.put("outcome", result);
    n.put("subject", subject);
    n.put("version", version);
    return n;
  }

  private ObjectNode fail(String subject, String action, String code, String detail) {
    logger.error("{} {} failed: {}", subject, action, detail);
    synchronized (bookkeepingLock) {
      int count = failures.incrementAndGet();
      findings.add(Finding.error(code, subject, detail));
      if (count >= maxFailures && aborted.compareAndSet(false, true)) {
        findings.add(Finding.error("failure-budget-spent", "run", count + " failures reached the limit of "
            + maxFailures + ". The run stopped; rerun the dry run to see the remaining work."));
      }
    }
    return outcome(subject, action, "failed", null, null, detail);
  }

  /** A write succeeded but its stored result does not match the plan. */
  static final class VerificationException extends Exception {
    VerificationException(String message) {
      super(message);
    }
  }
}
