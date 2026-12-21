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

Open the first bank case, search PG102367 for a courier shortfall, or PG100140 for a resolved double charge. The export includes all cases regardless of the current filter. The Events view lists only signed HTTP deliveries. The sample also includes a file archive so the report works before the emitter runs.

Replay the supplied webhook_emitter.py with --url pointing to the base URL plus /webhooks/payments and --secret set to the configured test secret. Keep test access details in the portal's reviewer field only.

GET /api/report returns integer paise. GET /api/exceptions.csv exports rupees. GET /api/orders/{orderId} returns evidence. GET /api/events returns a count and the latest eight events. GET /api/cashfree-status returns cached daily service history from Cashfree. Team filters show each group’s bank impact. Copy case summary puts a draft on the clipboard. POST /api/import accepts all nine original CSV filenames under multipart field files, with X-Import-Key. POST /webhooks/payments verifies X-Signature over the raw body and matches X-Event-Id against the JSON ID.
