# CEDAR caDSR tools

> **This repository has moved.** The caDSR tools now live in
> [`cedar-adapters/cadsr`](https://github.com/metadatacenter/cedar-adapters/tree/main/cadsr).
> They are offline-only tools, outside the core CEDAR release train. Make changes and open
> issues in `cedar-adapters`. This repository is kept for its history and existing links, and
> the instructions below describe the tools as they were when they moved.

Import NCI common data elements (CDEs) into CEDAR. Each supported value domain becomes
a versioned value constraint. Fields that share a domain bind to the same published
revision. The direct importer is the only CDE writer.

Build with Java 17 and the Maven wrapper.

    ./mvnw clean verify

## Import CDEs

Start with a private directory and the NCI public CDE XML or ZIP export.

    ./mvnw exec:java@cedar-cadsr-direct-import -Dexec.args="--offline --source /data/public-cdes.zip --work-dir /secure/cadsr-plan"

This reads local files only. Review the plan and answer crosswalk. Before applying,
run a connected dry run against the intended field and value constraint folders.
Only a reviewed connected plan can be applied. The [direct import guide](docs/direct-cadsr-import.md)
covers obtaining exports, access, dry runs, application, reconciliation and recovery.

The old combined command, ontology generation and upload have been retired. Remove
any scheduled invocation that still passes CDE or ontology options. No command here
regenerates the historical CADSR-VS catalog. Retain existing catalogs for older
fields while migrating them.

## Update categories

The separate category updater maintains the existing caDSR classification tree.
It can change or delete categories. It leaves every category outside the caDSR tree
alone. A category that caDSR no longer lists stays while it has children or an artifact
carries it, and the log identifies it. Check the target and the classification export
before running it. The Maven execution name is retained for category-only scripts.

    ./mvnw exec:java@cedar-cadsr-updater -Dexec.args="--server local --apikey <key> --update-categories --categories-file /data/classifications.zip"

The example shows placeholders. Keep credentials out of shell history and logs.
The archive must contain one classification XML document. The optional
`--cadsr-exec-folder` is a parent for temporary files. For existing FTP
installations, supply `--ftp-categories-folder`, `--ftp-host`,
`--ftp-user` and `--ftp-password` in place of the ZIP.
The old field folder argument is ignored. A combined category and CDE invocation
fails before any category changes.

## Translate a form

The translator reads a caDSR form, looks up its CDE fields in CEDAR and prints a
template. It needs `CEDAR_HOST` and `CEDAR_CADSR_ADMIN_USER_API_KEY` from the CEDAR profile.

    ./mvnw exec:java@cedar-cadsr-form-translate -Dexec.args="--form /data/form.xml"

For a question with an explicit answer list, translation matches exact codes against
the field's materialized classes using the default caDSR code namespace. An inline
list can be filtered and ordered. A shared list keeps its revision and order.
Translation stops if it cannot match the answers locally, would narrow a shared list
or would drop an inline default. Resolve those differences before retrying.
