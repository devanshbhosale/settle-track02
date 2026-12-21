# Settle

A payment reconciliation console for the fictional Pilgrim Track 02 pack. [Build log](BUILD_LOG.md) · [November exceptions](output/exceptions.csv)

## Run locally

Use JDK 21, Maven 3.9 and Node 22. From the repository root run

```sh
npm ci --prefix ui
npm run build --prefix ui
mvn package
java -jar target/settle-1.0-app.jar
```

Open http://localhost:8080. Set WEBHOOK_SECRET and IMPORT_KEY as separate random environment variables before startup to enable writes. Keep them outside Git. Local H2 files live in target, so cleaning the build directory resets local data. Use DB_URL, DB_USER and DB_PASSWORD for a dedicated PostgreSQL JDBC connection. Use the supplied render.yaml as a Blueprint for a free Docker service with a dedicated PostgreSQL database.

## Review

Open the first bank case, search PG102367 for a courier shortfall, or PG100140 for a resolved double charge. Export all CSV includes all cases regardless of filters or review status. The Events view lists only signed HTTP deliveries. The sample also includes a file archive so the report works before the emitter runs.

Replay the supplied webhook_emitter.py with --url pointing to the base URL plus /webhooks/payments and --secret set to the configured test secret. Keep test access details in the portal's reviewer field only.

GET /api/report returns integer paise. GET /api/exceptions.csv exports rupees. GET /api/orders/{orderId} returns evidence. GET /api/events returns delivery totals, the latest eight unique events and up to 30 recent outcomes. GET /api/cashfree-status returns cached daily service history from Cashfree. Team filters show each group’s bank impact. Copy case summary puts a draft on the clipboard. POST /api/import accepts all nine original CSV filenames under multipart field files, with X-Import-Key. POST /webhooks/payments verifies X-Signature over the raw body and matches X-Event-Id against the JSON ID.

## Review shortcuts and workflows

- Press / for search, Esc to clear the focused search, and Up or Down to move between cases. Enter ₹100 for an exact exposure or 027679918244 for a courier airway bill.
- Expand a trail step to inspect its source row. Monetary values in those rows retain their original source units. A full batch is a transfer shared by multiple items.
- Use the team, status and advanced filters together. Select rows for a recovery scenario and a filtered CSV. Copy handover includes team totals and up to five visible or selected cases. It never sends a message.
- Investigation notes use a random browser cookie and database history. Keep the cookie to revisit your work. Resolve and reopen require reasons. Use fictional notes only.
- The import dialog validates all nine files with POST /api/import/preview before offering replacement. POST /api/import checks the snapshot in If-Match when provided. Both require X-Import-Key.
- GET /api/desk returns report, timestamp, channels, totals and snapshot ID. GET /api/trail?query=PG102367 looks up the source records. GET and POST /api/cases read and append private case entries.
