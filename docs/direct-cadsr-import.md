# Direct caDSR Import

The importer publishes each supported caDSR value domain as a standalone CEDAR value
constraint and binds each CDE field to its exact published revision. Only the CEDAR
resource server is needed for a connected import. An offline plan reads local files.

The former combined CDE and classification updater has been retired. Use the
[category updater](../README.md#update-categories) separately when refreshing the
caDSR tree. The importer retains historical answer identifiers for the migration
crosswalk. It generates no ontology and makes no BioPortal requests.

## How caDSR Records Become CEDAR Artifacts

A caDSR value domain is identified by its public ID and version, such as `2015552v3`. The importer maps every
distinct domain key once, however many CDEs use it, and publishes one value constraint for it. All CDEs that share
the domain bind to that one revision. The constraint is named after the domain, with the key as a suffix, for
example `Smoking status (2015552v3)`. The suffix lets a later run recognize the revision even when its local
records are lost.

The value domain determines which CEDAR rules the importer can represent.

- An enumerated domain becomes an explicit coded list. Each permissible value becomes one entry, labeled with its
  value meaning and identified by an IRI that the importer mints from the domain public ID and the exact code.
- A non-enumerated character domain becomes a string constraint with the source's minimum and maximum lengths.
- A non-enumerated numeric domain becomes a number constraint with its number type, bounds, decimal places and unit.
- A non-enumerated temporal domain becomes a temporal constraint. By default its only rule is its datatype, which is
  `xsd:date` for `DATE`, `xsd:time` for `TIME`, and `xsd:dateTime` for `DATE/TIME`, `DATETIME`, `xsd:dateTime`
  and `java.sql.Timestamp`. The field that binds to it is a temporal field.

An ordinary answer IRI has the form `<namespace><domain public ID>/codes/<percent-encoded code>`. It depends on nothing else,
so a new label, a new domain version or a corrected concept mapping leaves the identity of an answer unchanged.
Codes are kept exactly as caDSR states them, so `01` and `1` remain different answers.
Some exports include control characters in descriptions or labels. The importer escapes these
in quoted YAML so the receiving parser can recover the original text. Review unexpected characters
in the source before publishing. The importer does not guess replacement punctuation.

A new version of a caDSR domain becomes a new revision of the same value constraint series. The first revision of a
series is published as version 1.0.0, and each later domain version raises the minor version. A revision is never
rewritten after publication. When the same domain version arrives with different rules, the importer reports a
conflict and publishes nothing for that key.

### Repeated codes in one domain revision

A source row can have the same submitted code as another row and point to a different
value meaning. The importer groups by the **exact code**. A new field can offer that code
once in two cases.

- **One current row** (`sole-current`). Use the current row's label. A row with an explicit
  end date counts as retired, following the export convention used elsewhere in this importer.
  Dates must parse and an end cannot precede its own start. The importer makes no inference
  about a past answer from its date. It does not consult the workstation clock.
- **One shared display** (`shared-display`). All current labels match apart from case, and
  all current rows agree on a nonempty sequence of concepts, origins and concept order.
  A compound mapping needs one position per component. Prefer a label identical to the code,
  then the lexically first attested spelling. Keep the distinct source meanings separately.
  No individual meaning identifier or definition represents the group.

For example, a retired meaning for `01` and one current meaning allow one new option for
`01`. By default, two current meanings “Unable” and “With difficulty” block the **whole domain**, even
if every other code is clear. Missing identity, inconsistent dates and missing current
labels in a collision also block publication. Excluding retired codes cannot resolve a
conflict between current meanings.

For new fields, opt in with `--separate-code-meanings` to offer each conflicting current meaning as
a separate choice. The example above then offers both “Unable” and “With difficulty”. Each row must have
a distinct value meaning ID and version pair, a label and valid dates. A conflict with retired rows,
an incomplete identity or a repeated identity still blocks the entire domain. The two single-choice
cases above keep their previous identifiers and labels.

The identity of a separate answer is
`<namespace><domain public ID>/meanings/<meaning ID>/versions/<meaning version>/codes/<code>`.
Each path value is percent-encoded independently. Labels that match apart from case within that code
gain a suffix such as `[caDSR VM 311 v1]`. Keep the full IRI when exporting or comparing answers.
The submitted code alone cannot distinguish these choices. No historical answer is assigned to one
of them. The option changes the plan digest and must match on dry run, apply and reconciliation.

The planner considers definitions independently of CDE workflow eligibility. Review newly proposed
definitions with no eligible field and check each series against the destination. An earlier revision
that now qualifies can change the proposed version numbers of later revisions in an empty catalog.

In `plan.json`, inspect the domain's `source.codeCollisions` for the decision and every
candidate row. The original conflict reason remains visible alongside `projection: separate-meanings`.
A mapped domain also carries this evidence under `codeCollisions` in
`crosswalk.json`. Source-specific identifiers stay in those rows. The answer's
`legacyValueIds` is empty for a repeated code with several meanings. Keep these files private.

**Existing fields** are retained for review (`code-meaning-review-required`) even with
`--allow-widening`. Only an exact published binding or a verified retry of a draft this
importer created with the same binding can proceed. A recorded collision also protects
a binding when a later source version stops repeating the code. The ledger stores a
separate history digest. A changed history for the same domain revision blocks reuse,
even when the visible labels and rules match. With a lost ledger, matching published
rules can establish a new baseline but cannot reconstruct prior meaning history.
Keep the ledger, its pending journal and earlier crosswalks together.

### Temporal Domains

By default a temporal definition holds only its datatype. Legacy fields keep their granularity, clock and
time-zone switch in `_ui`. Two fields sharing one legacy definition can have different settings.

The importer derives a temporal type only from the caDSR datatype, never from a display format. The display format
selects the granularity of a field the importer creates. `MM/DD/YYYY` gives granularity `day`, and
`TIME (HR(24):MN)` gives granularity `minute` with a 24-hour clock. A format with coarser precision than its type,
such as `YYYY` for a date or `hh:mm` for a time, still selects its own granularity, and the plan reports
`temporal-precision-reduced`. An unknown format such as `hh:mm:rr` blocks automatic binding with
`temporal-display-format-unrecognized`. A format that conflicts with the datatype also blocks binding.
The legacy field creation request includes the precision and any clock and time-zone settings. Without a display format, a
date field shows days, and a time or date-and-time field shows seconds on a 24-hour clock with the time zone switched
off.

The plan reports the display format and lengths as warnings and keeps them with the datatype under `source` on
the domain. CEDAR stores a typed value and does not enforce the original display string. A minimum or maximum
value, a unit or decimal places normally prevent temporal binding.

One clock format states its precision twice. For `TIME` with the exact mask `TIME (HR(24):MN)`, a fixed four-digit
width and `DecimalPlace=0`, the hour and minute occupy all four digits. A field with minute granularity rejects
fractional and nonzero seconds. The plan records the zero as `source.decimalPlace` and reports
`temporal-whole-minute-clock`. The exception requires both lengths to be four and no unit, range or permissible
values. The importer retains an incompatible existing field without rebinding it. It checks that a bound field
uses a 24-hour clock with minute granularity and no time zone.

Some caDSR datatypes do not identify one temporal type. `java.util.Date` and the ISO 21090 and HL7 timestamp flavors
can hold a date, a date and time, or a value of reduced precision. They are refused as `temporal-datatype-ambiguous`.
Quantities of time, such as `ISO21090PQTIMEv1.0`, default to `temporal-duration-unsupported`, and intervals, such
as `HL7IVLTSDATEv3`, as `temporal-interval-unsupported`. Datatypes match only their exact spelling. An enumerated
temporal domain remains a coded list, and SAS dates and times remain integers, as before.

After binding, the importer checks that the field stores exactly the bound type as its `temporalType`, holds no rule
of another family, and remains a temporal field whose granularity that type can show.

### Shared temporal rules (offline)

Use `--offline --temporal-rules` separately from the duration comparison. The same format table selects
`granularity` on the definition. Clock-bearing rules include `timezoneEnabled: false`. Dates omit it.
Only the clock format stays local. A bound field takes `temporalGranularity` and `timezoneEnabled` from the
pinned revision in `_valueConstraints`. The importer checks both settings when comparing definitions and
verifying fields. Conflicting source records block the domain. Conflicting UI and constraint copies, a
different policy, or an existing field without that exact binding require review. This option does not
migrate published fields or replace a datatype-only revision.

### Native Boolean (offline)

Use `--offline --boolean` to compare a plan with the default refusal. The option adds
`nativeBoolean: true` to the plan and participates in its digest. Live inventories and apply are excluded.
Enumerations take precedence, including two-code lists. Keep the crosswalk with the plan to retain
the submitted codes, value meaning IDs and versions, and concept provenance.

Only the reviewed primitive `java.lang.Boolean` domain 2178538 v1 in a released CDE is eligible.
The planner checks the source definition, XML restrictions, dependencies and missing-value indicators.
Each eligible field retains its own wording and points by domain key to one planned `xsd:boolean`
definition. A server ID is unavailable offline. Inspect `boolean-review-required` findings for other
revisions, aliases, ISO null flavors or ambiguous source content. No answers or defaults are converted.

### Native duration

Use `--duration` to map the reviewed elapsed-time domain `2848092v1` (`ISO21090PQTIMEv1.0`) to a native
`xsd:duration` definition and `duration` fields in offline dry runs, live dry runs, apply, and reconcile
runs. `--duration` and `--duration-text` are mutually exclusive; `--temporal-rules` and `--boolean` still
require `--offline`.

The native plan maps only non-enumerated `2848092v1` with datatype `ISO21090PQTIMEv1.0` and no unit,
display mask, lengths, range, decimal places or permissible values. It proposes one `xsd:duration` definition
without bounds or component limits. Each `duration-field` points to that domain and would bind to the exact
published ID and version. An offline plan cannot supply a server ID. Verify `_ui.inputType` is `duration`,
`_valueConstraints.durationType` is `xsd:duration`, and every reference matches the same published revision
in the in-memory test. Counts alone cannot distinguish this mapping from the text trial.
Historical clocks and text remain unchanged even with `--allow-widening`.

The separate minute domain `2719039v1` stays held. A numeric field with unit `min` can preserve a fractional
count. A duration with both endpoints set to `minute` requires exact whole minutes. The source gives an
eight-character limit and no decimal precision. Neither a numeric maximum nor a whole-minute requirement
follows from that length. Review both before choosing a representation.

### Experimental duration text

Leave `--duration-text` off for a batch that requires typed durations. Enabling it creates one reusable
`xsd:string` definition for domain `2848092v1` and binds new text fields to it. A pattern mismatch flags
the answer as invalid but still permits saving. The plan records the original datatype and a local
`quantity-text-v1` profile, emits `duration-text-profile` and requires a new digest for apply.

The XML gives examples but supplies no lexical grammar. The trial accepts one or more nonnegative
integer or decimal quantities separated by commas, for example `2 months`, `1.5 hours` or
`1 day, 2 hours`. Each number needs a space followed by the lowercase singular or plural of
millisecond, second, minute, hour, day, week, month or year. This checks spelling and structure only.
It leaves unit order, repetitions and grammatical number alone. There is no unit conversion or
duration arithmetic.

The trial requires a non-enumerated `ISO21090PQTIMEv1.0` domain of exactly that revision, without
a fixed unit, mask, range, length, precision or permissible values. Other duration domains stay on
hold. Existing clocks and unrelated text fields stay unchanged even with `--allow-widening`.
Replay checks the bound revision and the stored pattern before accepting a previous binding.

### Fields

A CDE becomes a field whose `schema:identifier` is the CDE public ID and whose version is the CDE version padded to
three parts, as in the legacy tool. The preferred question text becomes the field's preferred label, and the
alternate question texts become alternate labels. Only CDEs with workflow status `RELEASED` are imported, again as in
the legacy tool.

### Existing Fields

A field the legacy updater created keeps its identity. A published legacy field is immutable, so the importer
creates its successor revision, binds the successor and publishes it with the next patch version. Templates and
recorded answers that use the earlier revision are untouched. A draft field is bound in place after the importer
saves a copy of the original.

Before it rebinds an existing field, the importer compares the field's current rules with the new ones. A new
definition that accepts more answers than the field does today would silently widen the field, so the importer
retains the field unless the operator passes `--allow-widening`. A field whose answers are stored with a different
shape, such as a text field for a coded domain, is always retained. Legacy fields that point at the CADSR-VS value
sets cannot be compared without BioPortal. The plan marks them `UNVERIFIABLE` with a warning, and the importer
rebinds them.

Temporal and literal fields both store answers as values, so the importer also compares field families. A field is
rebound to a temporal definition only when it is a temporal field of the same temporal type and shows a granularity
that type can show. A text field, a field of another temporal type, or a field with neither a temporal input type
nor a temporal type is retained, even with `--allow-widening`. A temporal field is never rebound to a coded, string
or numeric definition. A rebound temporal field keeps its granularity, clock, time-zone switch, default and flags.
For an ordinary display preference, the plan notes a difference and keeps the field's choice. For a fixed-width
whole-minute clock, the plan blocks rebinding if the existing field cannot preserve the stated precision.

### What Is Not Converted

Outside the offline Boolean trial, non-enumerated Boolean domains are held. URI domains, ambiguous temporal datatypes,
durations outside the selected opt-in profile, intervals of time, temporal domains with
ranges, units or unrepresentable precision, domains with an empty or
ambiguous enumeration, and domains whose stated bounds contradict each other are reported as unsupported. Their CDEs
are not converted, and an existing field for such a CDE is retained unchanged. The plan lists every such CDE with a
reason code.

The importer reports a display format such as `YYYY-MM-DD` without deriving a regular expression from it.

## Obtaining a bulk export

NCI publishes [CDE XML](https://cadsr.nci.nih.gov/ftp/caDSR_Downloads/CDE/XML/) and
[classifications](https://cadsr.nci.nih.gov/ftp/caDSR_Downloads/Classifications/XML/)
over HTTPS. The bulk files can be read independently of the individual-record API. A first
offline plan requires only the CDE archive, a private work directory and a built importer.
The offline planner operates entirely on the downloaded files.

Check the two directory timestamps separately. The rolling CDE filename can point to a different
date each time. Use the [dated CDE archive](https://cadsr.nci.nih.gov/ftp/caDSR_Downloads/CDE/XML_Archive/)
and the [classification history](https://cadsr.nci.nih.gov/ftp/caDSR_Downloads/Classifications/XML_Archive/)
to obtain a reproducible pair where possible. An archived file whose name ends with a date must be
saved with a final `.zip` suffix. Record the URLs, dates and digests. Verify the archive contents
before using them. A successful HTTP response does not establish currency or category coverage.

For example, this makes a new offline plan using a dated CDE archive. Run it from the built repository.

```bash
(
  set -eu
  umask 077
  work=$(mktemp -d)
  printf 'Offline plan directory %s\n' "$work"
  base=https://cadsr.nci.nih.gov/ftp/caDSR_Downloads
  curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
    "$base/CDE/XML_Archive/releasedCDEsXML-OD.zip.2026-06-18" -o "$work/public-june.zip"
  unzip -tq "$work/public-june.zip"
  shasum -a 256 "$work/public-june.zip"
  ./mvnw exec:java@cedar-cadsr-direct-import \
    -Dexec.args="--offline --source $work/public-june.zip --work-dir $work/plan"
)
```

The archive in this example had SHA-256
`e37f90a790a987747fdb87d7cbe9937bc342cd5d8ec9a80420273135681b6494`.
For a current run choose an appropriate available version. Keep the classification archive separate
from the CDE inputs. Review unresolved category IDs before any apply. Even an export pair dated the
same day can have missing links. An offline plan counts potentially bindable fields assuming empty
folders. It cannot validate a replacement for historical answers or authorize any writes.

The importer accepts both `NonEnumerated` in older examples and `Non-enumerated` in NCI bulk XML.
It keeps the same datatype and bounds checks for both spellings. A domain marked
`Enumerated by Reference` needs an authoritative expansion. The planner reports
`external-enumeration-unresolved` even if the XML includes links or fallback codes.

### Scalar datatypes in bulk XML

The planner recognizes two additional exact datatype names on non-enumerated domains.

- `SAS Char` maps to `xsd:string` with the stated minimum and maximum lengths. It can hold multiple
  characters. A unit, numeric bounds or decimal precision blocks this mapping.
- `Floating-point` maps to `xsd:float` with the stated bounds, decimal places and unit. A number
  already contains at least one character. An explicit maximum length or a minimum beyond zero or
  one blocks the mapping with `numeric-length-unsupported`. CEDAR numeric rules cannot enforce a
  character count.

The domain's `source` entry in the plan keeps the original scalar properties separate from the
published rules. A display mask such as `9999.99` triggers a warning and supplies no numeric bounds.
A non-enumerated domain of either type that also lists permissible values requires review.
An ordinary enumerated domain still produces a coded list.

## Before You Start

Prepare the import with these prerequisites.

- A build of this repository with Java 17 and Maven.
- A CEDAR API key of the caDSR administrator user, held in an environment variable. The default variable is
  `CEDAR_CADSR_ADMIN_USER_API_KEY`. The key never appears on the command line or in any output file.
- Two CEDAR folders that the administrator user can write to. One folder holds the value constraints and the other
  holds the CDE fields. For a first migration, the field folder is the folder the legacy updater used, so that the
  importer finds the existing fields.
- The caDSR CDE export as XML files, ZIP archives or a directory of either.
- A private work directory. It holds the plan, the ledger and the reports of every run, and it must survive between
  runs.

Refresh the existing CEDAR caDSR categories using the category-only workflow before importing fields.
The direct importer uses these categories to classify new fields. Keep credentials out of command history.

## Running an Import

Every import follows the same three steps: a dry run produces a plan, the operator reviews it, and an apply run
executes exactly that plan.

### Dry Run

A dry run reads the export and the current CEDAR state and writes the plan. It makes only read requests.

    mvn exec:java@cedar-cadsr-direct-import -Dexec.args="--source /data/xml_cde.zip --work-dir /secure/cadsr-work --server staging --constraint-folder <constraint-folder-id> --field-folder <field-folder-id>"

The dry run prints the plan digest. Look in the work directory for both reports.

- `plan.json` lists every domain and every CDE with the action planned for it, every finding, and summary
  statistics. It contains no timestamps and no local paths, so the same inputs always produce the same plan and the
  same digest.
- `crosswalk.json` lists, for every coded entry, the caDSR code, the answer IRI, the value meaning identity, the
  concept codes and legacy identifiers where a direct correspondence is available.

For a first look without CEDAR access, add `--offline`. An offline plan treats CEDAR as empty and cannot be applied.

### Reviewing the Plan

Read the domain state and action together to see which definitions will change.

| Action | Meaning |
|---|---|
| `CREATE` | Publish the first revision of a new series. |
| `REVISE` | Publish the next revision of an existing series. |
| `PUBLISH_DRAFT` | Publish a draft that an interrupted run left behind. |
| `REUSE` | The exact revision is already published. Nothing is written. |
| `NONE` | Nothing is published. The `reasonCode` says why. |

The field action tells you what will happen to each CDE.

| Action | Meaning |
|---|---|
| `CREATE_BOUND` | Create, bind and publish a new field, then attach its categories. |
| `SUCCESSOR_AND_BIND` | Create the successor of a published field, bind and publish it. |
| `UPDATE_DRAFT` | Bind a draft field in place and publish it. |
| `PUBLISH_BOUND_DRAFT` | Publish a bound draft that an interrupted run left behind. |
| `ALREADY_BOUND` | The field is bound to the exact revision. Nothing is written. |
| `RETAIN` | The existing field stays as it is. The `reasonCode` says why. |
| `UNCONVERTED` | No field exists and none is created. The `reasonCode` says why. |

Read the findings with severity `ERROR` first. They name every conflict, every refused widening and every domain
that cannot be converted. The statistics show how many domains are shared, how large the coded lists are and how
many fields each action affects. `retirementCandidates` lists fields in the field folder whose CDE version no longer
appears in the export. The importer never retires them itself.

### Apply

An apply run repeats the dry run and refuses to write unless the new plan has the reviewed digest. Pass the digest
from the reviewed dry run.

    mvn exec:java@cedar-cadsr-direct-import -Dexec.args="--mode apply --plan-digest sha256:<digest> --source /data/xml_cde.zip --work-dir /secure/cadsr-work --server staging --constraint-folder <constraint-folder-id> --field-folder <field-folder-id>"

The digest covers source files, mapping options, ledger state, inventory, resource server and both folder IDs.
Changing any of those inputs invalidates the reviewed plan. The importer then
writes the new plan, writes nothing to CEDAR and exits with status 2. Review the new plan and apply with its digest.

Writing to production also requires `--allow-production`.

The importer publishes definitions before fields and checks the saved rules. The operation spans multiple
requests. A failure may leave a draft or an already published revision. The importer stops after 25 failed
items by default. Use `--max-failures` to change the limit.

Inspect `apply-<digest prefix>.json` for individual outcomes and `reconciliation.json` for the updated plan.
`reconciled` describes a stable replay with no pending writes or binding discrepancies. `complete` also requires
a nonempty live catalog without errors, retained fields or unconverted CDEs. A stable replay can still leave
unsupported CDEs unconverted.

### Reconcile

Recompute the report without writing to CEDAR.

    mvn exec:java@cedar-cadsr-direct-import -Dexec.args="--mode reconcile --source /data/xml_cde.zip --work-dir /secure/cadsr-work --server staging --constraint-folder <constraint-folder-id> --field-folder <field-folder-id>"

Review the unconverted CDEs and compare each rebound field with its predecessor. Check any change in
permissible answers against the original records before migration.

Use the exit status to decide whether to proceed.

| Status | Meaning |
|---|---|
| 0 | Success. After apply or reconcile, conversion is complete. Review warnings separately. |
| 1 | Invalid options. |
| 2 | A changed plan, missing production opt-in or failed read stopped the run. |
| 3 | The apply run had failed items. |
| 4 | Conversion is incomplete. Review excluded CDEs even if no writes remain. |

## Retries and Recovery

Run one importer per work directory and destination at a time. Keep the work directory private.
During apply the importer appends each recorded change to `ledger.json.pending` and flushes it to disk.
At the end it replaces `ledger.json` with a complete checkpoint and removes the pending file. Back up both
files together when both exist. A subsequent run replays pending changes, including when the first run stopped
before the initial checkpoint. On a truncated or inconsistent journal, stop and compare the last changes with
CEDAR before recovering from backup.

To retry after a failure or an interruption, run the dry run again and apply the new plan. Completed work plans as
`REUSE` or `ALREADY_BOUND`, and interrupted work resumes where it stopped. A draft value constraint that was created
but not published plans as `PUBLISH_DRAFT`, and a bound field draft plans as `PUBLISH_BOUND_DRAFT`. Inspect any interrupted creation before retrying.

When the ledger is lost, the importer recovers from CEDAR itself. A published revision whose name carries the domain
key and whose rules are identical to the planned ones is adopted, and the plan marks it `recovered`. A revision whose
name carries the key but whose rules differ is reported as a conflict for review. Fields are recovered through their
`schema:identifier` and version.

When the ledger names a revision that CEDAR no longer returns, or one whose rules have changed, the importer blocks
that domain. Investigate the revision in CEDAR before you edit the ledger.

## Rollback

Use `rollback.json` from apply or reconcile to identify the revisions involved before undoing any changes.

- `fieldSuccessors` lists successor revisions with their published predecessors. To roll back, stop using the
  successor in templates. The predecessor is unchanged.
- `fieldsBoundInPlace` lists draft fields that were bound in place, with the file under `snapshots/` that holds each
  original. To roll back, restore the original content from the snapshot.
- `fieldsCreated` lists fields the importer created. They can be deleted while no template uses them.
- `constraints` lists the value constraint revisions. A published revision can be deleted only when no field binds
  it.

The importer never deletes anything and never detaches a binding, so rollback is a manual and reviewed step.

## Options

Choose an export, work directory and destination.

| Option | Meaning |
|---|---|
| `--source <path>` | An XML file, a ZIP archive or a directory. Repeatable. Required. |
| `--work-dir <dir>` | The private work directory. Required. |
| `--mode <mode>` | `dry-run` (default), `apply` or `reconcile`. |
| `--server <name>` | `local`, `staging` or `production`. |
| `--resource-server-url <url>` | An explicit resource server URL. Omit `--server` when specifying the URL. |
| `--apikey-env <variable>` | The environment variable that holds the API key. |
| `--constraint-folder <folder>` | The folder of the value constraints. |
| `--field-folder <folder>` | The folder of the CDE fields. |
| `--offline` | Plan without CEDAR access. Dry run only. |

The following options control writes and request timeouts.

| Option | Meaning |
|---|---|
| `--plan-digest <digest>` | The reviewed plan digest. Required for apply. |
| `--allow-production` | Permits apply against production. |
| `--max-failures <n>` | The number of failed items after which an apply run stops. Default 25. |
| `--concurrency <n>` | Parallel worker threads for inventory reads and independent writes. Default 8. |
| `--no-inventory-cache` | Bypass `work-dir/inventory-cache.jsonl` and fetch every artifact live. |
| `--timeout-seconds <s>` | The timeout of each CEDAR request. Default 60. |

Changing any of the following options changes the plan digest.

| Option | Meaning |
|---|---|
| `--code-namespace <iri>` | The namespace of answer IRIs. Default `https://repo.metadatacenter.org/cadsr/value-domains/`. Choose it once, because changing it later changes every answer identity. |
| `--code-source-acronym <acronym>` | The source acronym of coded entries. Default `LOCAL`. |
| `--separate-code-meanings` | Offer conflicting current meanings as separate, version-qualified answers when each is fully identified. Off by default. |
| `--duration` | Map reviewed elapsed-time domain `2848092v1` to native `xsd:duration`. Off by default; excludes `--duration-text`. |
| `--duration-text` | Try [quantity-and-unit text](#experimental-duration-text) for new fields of domain `2848092v1`. Off by default. |
| `--exclude-retired-codes` | Leaves permissible values with an end date out of each definition. By default they stay, so that recorded answers remain valid. |
| `--allow-widening` | Rebinds existing fields even when the new rules accept more answers. |

## Limitations

- The connected test in `cedar-test-artifacts/contracts/value-constraints/coverage/connected` accepts
  `--cadsr /path/to/cedar-cadsr-tools`. It uses two temporary CEDAR services with disposable stores, synthetic
  fields and a local terminology stub. Verify the full export on staging and repeat it before reingestion.
- A successor field carries the next patch version, so its version no longer equals the padded CDE version. Later
  runs find it by following the successor link from the original field or through the ledger.
- Categories are attached only to fields the importer creates. A successor revision keeps the categories of its
  predecessor if the server carries them over. If attaching categories fails, the field stays bound and published
  and the apply report contains a warning. Categories are not attached again automatically.
- Outside offline planning, non-enumerated Boolean and URI domains, and temporal datatypes that do not identify one temporal type, are not converted.
- The [form translator](../README.md#translate-a-form) can match explicit local codes.
  Questions that still depend on external value sets need a materialized list before translation.

## Local verification

Use Java 17 with the matching CEDAR dependencies installed. These checks cover the direct
importer, including the planner, XML reader, publication client and recovery ledger.

```sh
./mvnw -Pnullaway clean compile
./mvnw clean verify
```

The second command runs the repository tests and enforces the configured JaCoCo line
and branch floors. For server behavior, use the optional caDSR check in the value-constraint
contract's `coverage/connected` directory with disposable stores.
