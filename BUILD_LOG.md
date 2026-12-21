# Settle | Track 02

## The finance question

Has a customer paid, has the provider settled that payment, and can finance find the matching bank credit? An order marked paid answers none of those questions by itself. The review queue starts with the largest amounts at stake. Selecting a row shows its source references, the impact on bank receipts and the next check.

## Data flow

```
Nine CSV reports  -> guarded import -> active SQL snapshot ------+
Supplied offline archive -> sample order set only --------------+--> Java ledger -> report + CSV
Gateway -> raw-body HMAC -> unique event ID in SQL -> events ----+        |
                                                                         v
Cashfree public service history -> dated context ------------------> React review
```

A single Java 21 Spring Boot process serves React and REST. JDBC stores the active reports and accepted webhook bodies. The built-in sample works on first boot. The local database is H2 in PostgreSQL mode. The Render configuration selects PostgreSQL. Keeping the files as text makes the original inputs easy to replay. At higher volumes, use indexed payment and settlement tables and incremental updates.

## Counting money

- Parse rupees exactly with BigDecimal and store integer paise. Derive the order month in India time and the observation cutoff from the last bank row. Never age this historical report against today's date.
- Treat the supplied offline event archive as a source file for the matching sample order set. The UTC export misses 22 successful captures and two failures at the start of November. Nine captures belong to December. Other months require their own signed events to cover missing exports.
- Match captures to orders by ID. An earlier failed attempt does not invalidate a later capture. A fully reversed extra capture is resolved. Duplicate and orphan captures still contribute to the money the gateway owes.
- Start from gross billable orders, add extra captures, deduct fees including GST, successful refunds and open or lost disputes as of the cutoff. Ignore zero-value replacements, won disputes and later disputes. A failed refund leaves a customer obligation.
- Compare the net sum of signed settlement items per UTR and COD remittances per remittance reference to matching bank credits. Never infer a bank receipt from a settlement alone. The 10-day COD window and two-day gateway window use calendar days. Treat missing payments as overdue on the due date at close.
- Separate gross exposure from net bank impact. For an unsettled capture, the export shows the captured amount and the bank gap excludes fees. Refunded duplicates and unresolved customer obligations cannot be counted as missing bank deposits.
- The gap is a sum of independent case impacts. Any residual appears in the calculation heading. Never force an unexplained difference into a balancing entry.

## November check

5,000 orders. ₹54,80,521.05 gross + ₹12,797.90 extra captures less ₹85,836.26 fees, ₹32,234.23 processed refunds and ₹3,421.00 disputes gives ₹53,71,827.46 expected.

₹50,84,720.13 bank credits + ₹1,85,327.35 in transit + ₹1,01,779.98 explained gap = ₹53,71,827.46.

48 review items across ten types. Four of eight double captures were reversed. One missing batch accounts for ₹79,720.43. A separate bank credit is ₹250 short. The supplied answer key is private, so these are calculated findings.

## Test evidence and AI use

Codex inspected the challenge pack, profiled the sample, generated implementation and tests, and helped troubleshoot packaging. The original suggestion used Next.js. The final build uses Spring Boot, JDBC, React and Maven to align with the developer's existing stack. A naive check of all duplicate captures would have flagged four resolved cases. Comparing payment IDs with processed refunds corrected that approach. The first Windows packaging attempt collided with a running JAR, so the executable now uses an app classifier and preview runs from a separate copy.

The supplied emitter sent 3,740 requests locally. 3,739 succeeded, including duplicate event IDs. The forged request was rejected. SQL held 3,619 unique events. The export was byte-identical before and after the replay. A JUnit check changes a bank credit and expects one fewer exception. Other tests exercise authentication, duplicate handling, temporal boundaries, rollback on malformed input and the CSV snapshot.

## Limitations and cost

This is a single-company demo with public fictional results. Imports replace one active snapshot. There is no multi-user access model. Use test data only. Event history persists across imports. Successful states take precedence over failures. The receipt time is used for the activity feed. A stream-only capture has no known fee until settlement or a gateway export supplies it. Unmatched bank references are ignored to exclude unrelated deposits. Split COD shipments, repeated settlement entities, refunds outside the selected month without a matching export and missing coverage days need more work. A future version should show per-source completeness and quarantine inconsistent files.

Target cost is ₹0 within free allowances. No LLM inference is used. The Cashfree status request sends no order data. Successful snapshots are cached for 15 minutes. Failure triggers a one-minute backoff. A provider outage or a change in the public page layout can make service history unavailable. Free services can cold-start and the free Render database expires after 30 days. Verify hosted behavior separately from local tests.

The first Render launch reached PostgreSQL but failed because the assumed database name did not exist. The Blueprint now reads the provisioned database name alongside the host and credentials.

## Second review

The USD conversion did not help identify a missing transfer. Its replacement reads [Cashfree's public service history](https://statuspage.cashfree.com/) over HTTP. Payment Gateway and Payouts have separate daily records. The case panel uses the date of the payment or settlement, which may differ from the refund date. An incident provides context only. It never changes amounts, status or priority. Stale snapshots are labelled. Missing dates mean unknown.

The team filters propose one way of routing work. Finance checks bank differences, couriers handle COD issues, support handles customer charges and unmatched payments, and payments staff check captures and payouts. Case summaries copy to the clipboard for a human to review. Nothing is sent automatically.

The first batch comparison could overlook an incorrect individual payout. The ledger now compares each known capture less fees against its settlement line separately from checking the bank transfer. A one-paise test produces offsetting gaps at those two stages. Other changes cover pending checkouts, post-month refunds before the cutoff, import header validation and limiting webhook bodies before parsing.

The initial 25 JUnit tests cover the original month plus targeted variations, including a January fixture, dispute dates, provider parsing, malformed signed bodies, conflicting IDs and an invalid import after a successful one. The full local replay used the supplied emitter. The public application starts with the supplied archive. An empty Events tab only means no signed deliveries have been recorded there.

## Investigation workflow

The dashboard keeps three facts separate. A case can have a gross exposure, a smaller net bank impact, and a human review status. The recovery preview subtracts only selected net impacts. It is a scenario. It cannot change bank evidence or the full export.

A reviewer can expand the transfer, inspect the original line and see the full bank batch separately. The CSV detail view omits customer email. Transfers are matched by reference, never by amount alone. The trail displays the supplied reports. Reconciliation notes also include webhook evidence. A new event need not have its own CSV row.

High priority starts at ₹1,000 in gross exposure. Smaller overdue remittances and settlements are marked overdue. Other duplicate charges and failed refunds are marked customer. This is a routing assumption, not a company policy. Filter by issue type to find every overdue case across amounts.

The demo uses a random HTTP-only, same-site cookie with a 30-day lifetime. Notes are private to that browser profile. They remain in SQL after cookie expiry until database cleanup. The case identity combines month, category, order, reference and exposure. A unique revision key rejects conflicting edits. This is a single-service demo without staff authentication or cross-device collaboration. Drafts stay in tab session storage. Use fictional notes only.

The guided importer validates filenames, headers and parseability, runs the reconciliation and shows differences before applying the month. The UI sends the original snapshot ID with the commit so another report change requires review. The direct API still accepts an authorised import without the optional preview guard.

The activity view combines unique signed events with separate duplicate and rejection records. Invalid bodies are discarded. Historical rejected attempts from before logging are unknown. Thirty backend tests passed in total. The additional tests cover source lookup, batch evidence, browser isolation and conflict checks, preview safety and rejection logging. Local browser tests exercised the complete case lifecycle, keyboard navigation, CSV selection and a nine-file preview. The local emitter run recorded 3,619 unique events, 120 duplicates and one rejected signature. These are local measurements.
