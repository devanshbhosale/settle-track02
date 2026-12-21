package in.ledger;

import java.io.*;
import java.math.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.apache.commons.csv.*;

final class Ledger {

    static final List<String> FILES = List.of(
        "store_orders",
        "razorpay_payments",
        "cashfree_payments",
        "refunds",
        "chargebacks",
        "razorpay_settlements",
        "cashfree_settlements",
        "cod_remittances",
        "bank_statement"
    );
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    record Payment(String order, String id, long amount, long fees, Instant time, boolean success) {}

    record Refund(String order, String payment, String id, long amount, boolean done) {}

    record Finding(
        String issue_type,
        String order_id,
        String payment_id,
        long amount,
        String explanation,
        String action,
        long bankGap
    ) {}

    record Report(
        String month,
        String cutoff,
        int orders,
        long expected,
        long received,
        long transit,
        long gap,
        long gross,
        long fees,
        long refunds,
        long disputes,
        long extra,
        List<Finding> issues,
        Map<String, List<String>> evidence,
        Map<String, String> cashfreeDays
    ) {
        String csv() throws IOException {
            var out = new StringWriter();
            try (var csv = new CSVPrinter(out, CSVFormat.DEFAULT)) {
                csv.printRecord("issue_type", "order_id", "payment_id", "amount", "explanation");
                for (var f : issues)
                    csv.printRecord(f.issue_type, f.order_id, f.payment_id, rs(f.amount), f.explanation);
            }
            return out.toString();
        }
    }

    static long money(String s) {
        return new BigDecimal(s).movePointRight(2).longValueExact();
    }

    static String rs(long n) {
        return BigDecimal.valueOf(n, 2).toPlainString();
    }

    static String id(String s) {
        if (!s.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}")) throw new IllegalArgumentException(
            "Invalid reference"
        );
        return s;
    }

    static List<String> headers(String csv) throws IOException {
        try (
            var parser = CSVParser.parse(
                csv.replaceFirst("^\uFEFF", ""),
                CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).build()
            )
        ) {
            return parser.getHeaderNames();
        }
    }

    static List<CSVRecord> rows(Map<String, String> files, String name) throws IOException {
        var format = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).build();
        try (var parser = CSVParser.parse(files.get(name).replaceFirst("^\uFEFF", ""), format)) {
            var rows = parser.getRecords();
            if (rows.stream().anyMatch(x -> !x.isConsistent())) throw new IllegalArgumentException(
                "Malformed " + name
            );
            return rows;
        }
    }

    final List<Finding> issues = new ArrayList<>();
    final Map<String, List<String>> evidence = new HashMap<>();
    final Map<String, Payment> payments = new LinkedHashMap<>();
    final Map<String, Refund> refunds = new LinkedHashMap<>();
    final Map<String, Long> batches = new TreeMap<>(),
        credits = new HashMap<>(),
        deductions = new HashMap<>();
    final Map<String, String> references = new HashMap<>(),
        batchIds = new HashMap<>();
    private static final int COD_DAYS = 10;
    private static final int GATEWAY_DAYS = 2;
    final Map<String, String> cashfreeDays = new HashMap<>();
    private final Map<String, Long> netItems = new HashMap<>(),
        returnedByPayment = new HashMap<>();
    private final Map<String, Integer> batchSizes = new HashMap<>();
    final Map<String, CSVRecord> orders = new LinkedHashMap<>(),
        cod = new HashMap<>();
    private final Map<String, List<Payment>> paid = new HashMap<>();
    private final Map<String, String> failed = new HashMap<>();
    private YearMonth month;
    private LocalDate cutoff = LocalDate.MIN;
    long gross, fees, returned, disputes, extra, transit, received;

    void note(String key, String line) {
        evidence.computeIfAbsent(key, k -> new ArrayList<>()).add(line);
    }

    void flag(
        String kind,
        String order,
        String ref,
        long amount,
        String why,
        String action,
        long delta
    ) {
        if (amount != 0) issues.add(new Finding(kind, order, ref, Math.abs(amount), why, action, delta));
    }

    static long units(CSVRecord r, boolean razor, String a, String b) {
        return razor ? Long.parseLong(r.get(a)) : money(r.get(b));
    }

    private void loadGateway(Map<String, String> files, boolean razor) throws IOException {
        String gateway = razor ? "razorpay" : "cashfree";
        for (var r : rows(files, gateway + "_payments")) {
            var time = razor
                ? Instant.ofEpochSecond(Long.parseLong(r.get("created_at")))
                : LocalDateTime.parse(
                      r.get("payment_time"),
                      DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss")
                  )
                      .atZone(IST)
                      .toInstant();
            if (
                !"INR".equals(r.get(razor ? "currency" : "payment_currency"))
            ) throw new IllegalArgumentException("Expected INR");
            String status = r.get(razor ? "status" : "payment_status");
            if (
                !(razor ? Set.of("captured", "failed") : Set.of("SUCCESS", "FAILED")).contains(status)
            ) throw new IllegalArgumentException("Unknown payment state");
            String key = id(r.get(razor ? "id" : "cf_payment_id"));
            var p = new Payment(
                id(r.get(razor ? "order_receipt" : "order_id")),
                key,
                units(r, razor, "amount", "payment_amount"),
                units(r, razor, "fee", "service_charge") + units(r, razor, "tax", "service_tax"),
                time,
                razor ? r.get("status").equals("captured") : r.get("payment_status").equals("SUCCESS")
            );
            if (!razor) cashfreeDays.put(key, time.atZone(IST).toLocalDate().toString());
            if (payments.putIfAbsent(key, p) != null) throw new IllegalArgumentException(
                "Repeated payment ID"
            );
        }
        for (var r : rows(files, gateway + "_settlements")) {
            String ref = id(r.get(razor ? "utr" : "utr_no")),
                entity = id(r.get(razor ? "entity_id" : "reference_id"));
            if (references.putIfAbsent(entity, ref) != null) throw new IllegalArgumentException(
                "Repeated settlement item"
            );
            long cost = units(r, razor, "fee", "service_charge") + units(r, razor, "tax", "service_tax");
            deductions.put(entity, cost);
            String batch = id(r.get("settlement_id"));
            if (
                !batchIds.computeIfAbsent(ref, key -> batch).equals(batch)
            ) throw new IllegalArgumentException("Conflicting UTR");
            if (!razor) cashfreeDays.put(
                batch,
                LocalDate.parse(
                    r.get("settlement_date"),
                    DateTimeFormatter.ofPattern("dd/MM/yyyy")
                ).toString()
            );
            long net = units(r, razor, "amount", "amount") - cost;
            netItems.put(entity, net);
            batchSizes.merge(ref, 1, Integer::sum);
            batches.merge(ref, net, Long::sum);
        }
    }

    Report run(Map<String, String> files, List<Event> events) throws IOException {
        readPeriod(files);
        loadGateway(files, true);
        loadGateway(files, false);
        readRefunds(files);
        for (var event : events) event.apply(this, month, cutoff);
        reconcileRefunds();
        reconcileDisputes(files);
        reconcileCaptures();
        reconcileOrders(files);
        reconcileBank();
        return finish();
    }

    private void readPeriod(Map<String, String> files) throws IOException {
        for (var r : rows(files, "store_orders"))
            if (orders.put(id(r.get("order_id")), r) != null) throw new IllegalArgumentException(
                "Repeated order"
            );
        month = YearMonth.from(
            OffsetDateTime.parse(orders.values().iterator().next().get("created_at")).atZoneSameInstant(
                IST
            )
        );

        for (var r : rows(files, "bank_statement")) {
            var day = LocalDate.parse(
                r.get("date"),
                DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH)
            );
            if (day.isAfter(cutoff)) cutoff = day;
            var parts = r.get("narration").split("/");
            if (
                parts.length >= 2 &&
                Set.of("NEFT", "IMPS").contains(parts[0]) &&
                !r.get("credit").isBlank()
            ) credits.merge(parts[1], money(r.get("credit")), Long::sum);
        }
        if (cutoff.isBefore(month.atDay(1))) throw new IllegalArgumentException("Bank coverage");
    }

    private void readRefunds(Map<String, String> files) throws IOException {
        for (var r : rows(files, "refunds")) {
            String key = id(r.get("refund_id"));
            if (
                !Set.of("processed", "failed").contains(r.get("status")) || refunds.containsKey(key)
            ) throw new IllegalArgumentException("Invalid refund");
            if (
                OffsetDateTime.parse(r.get("created_at"))
                    .atZoneSameInstant(IST)
                    .toLocalDate()
                    .isAfter(cutoff)
            ) continue;
            refunds.put(
                key,
                new Refund(
                    id(r.get("order_id")),
                    id(r.get("payment_id")),
                    key,
                    money(r.get("amount")),
                    r.get("status").equals("processed")
                )
            );
        }
    }

    private void reconcileRefunds() {
        for (var r : refunds.values()) {
            note(
                r.order,
                "Refund " +
                    r.id +
                    " · ₹" +
                    rs(r.amount) +
                    (r.done ? " processed" : " failed") +
                    " · " +
                    r.payment
            );
            if (!r.done) flag(
                "REFUND_FAILED",
                r.order,
                r.payment,
                r.amount,
                "Gateway rejected refund " + r.id + ".",
                "Check for a retry before reissuing the refund.",
                0
            );
            else {
                returned += r.amount;
                returnedByPayment.merge(r.payment, r.amount, Long::sum);
                if (!references.containsKey(r.id)) flag(
                    "REFUND_NOT_DEDUCTED",
                    r.order,
                    r.payment,
                    r.amount,
                    "Processed refund is absent from settlements.",
                    "Check the next payout.",
                    -r.amount
                );
            }
        }
    }

    private void reconcileDisputes(Map<String, String> files) throws IOException {
        var seen = new HashSet<String>();
        for (var r : rows(files, "chargebacks")) {
            if (
                !seen.add(id(r.get("dispute_id"))) ||
                !Set.of("open", "lost", "won").contains(r.get("status"))
            ) throw new IllegalArgumentException("Invalid dispute");
            if (
                LocalDate.parse(r.get("opened_at")).isAfter(cutoff) || r.get("status").equals("won")
            ) continue;
            long amount = money(r.get("amount"));
            disputes += amount;
            String pid = id(r.get("payment_id")),
                order = payments.containsKey(pid) ? payments.get(pid).order : "";
            note(
                order,
                "Dispute " + id(r.get("dispute_id")) + " · " + r.get("status") + " · ₹" + rs(amount)
            );
            if (!references.containsKey(r.get("dispute_id"))) flag(
                "DISPUTE_NOT_DEDUCTED",
                order,
                pid,
                amount,
                "Dispute deduction is absent from payouts.",
                "Confirm deduction date.",
                -amount
            );
        }
    }

    private void reconcileCaptures() {
        for (var p : payments.values().stream().sorted(Comparator.comparing(Payment::time)).toList()) {
            LocalDate date = p.time.atZone(IST).toLocalDate();
            if (date.isAfter(cutoff)) continue;
            if (!orders.containsKey(p.order) && !YearMonth.from(date).equals(month)) continue;
            note(
                p.order,
                date + " · " + p.id + " · ₹" + rs(p.amount) + (p.success ? " captured" : " failed")
            );
            if (!p.success) {
                failed.put(p.order, p.id);
                continue;
            }
            fees += p.fees;
            String ref = references.get(p.id);
            if (ref == null) {
                if (date.plusDays(GATEWAY_DAYS).isAfter(cutoff)) transit += p.amount - p.fees;
                else flag(
                    "UNSETTLED_PAYMENT",
                    p.order,
                    p.id,
                    p.amount,
                    "Captured payment has no payout after two days.",
                    "Request a settlement reference from the gateway.",
                    p.amount - p.fees
                );
            } else {
                long difference = p.amount - p.fees - netItems.get(p.id);
                flag(
                    "SETTLEMENT_ITEM_MISMATCH",
                    p.order,
                    p.id,
                    difference,
                    "Net payout differs from the captured amount less fee and GST.",
                    "Compare the gateway and settlement line items.",
                    difference
                );
                note(
                    p.order,
                    "Payout " + batchIds.get(ref) + " · " + ref + " · fee and GST ₹" + rs(p.fees)
                );
                note(p.order, bankLine(ref));
            }
            if (!orders.containsKey(p.order)) {
                extra += p.amount;
                flag(
                    "ORPHAN_PAYMENT",
                    p.order,
                    p.id,
                    p.amount,
                    "Capture has no matching store order.",
                    "Trace the receipt before allocating this credit.",
                    0
                );
            } else paid.computeIfAbsent(p.order, k -> new ArrayList<>()).add(p);
        }
    }

    private void reconcileOrders(Map<String, String> files) throws IOException {
        for (var r : rows(files, "cod_remittances")) {
            String ref = id(r.get("remittance_ref"));
            if (cod.put(id(r.get("order_id")), r) != null) throw new IllegalArgumentException(
                "Repeated COD order"
            );
            batchSizes.merge(ref, 1, Integer::sum);
            batches.merge(ref, money(r.get("remitted_amount")), Long::sum);
            batchIds.put(ref, ref);
        }
        for (var entry : orders.entrySet()) {
            var r = entry.getValue();
            String order = entry.getKey();
            long total = money(r.get("total"));
            if (
                !YearMonth.from(OffsetDateTime.parse(r.get("created_at")).atZoneSameInstant(IST)).equals(
                    month
                )
            ) throw new IllegalArgumentException("Import one month at a time");
            if (
                total < 0 || !Set.of("prepaid", "cod", "none").contains(r.get("payment_method"))
            ) throw new IllegalArgumentException("Invalid order");
            if (total == 0) {
                note(order, "Zero-value order · no collection due");
                continue;
            }
            if (
                "prepaid".equals(r.get("payment_method")) &&
                "pending".equals(r.get("financial_status")) &&
                !paid.containsKey(order) &&
                !"delivered".equals(r.get("delivery_status"))
            ) {
                note(order, "Pending checkout · no collection due");
                continue;
            }
            if (
                "cod".equals(r.get("payment_method")) && !"delivered".equals(r.get("delivery_status"))
            ) continue;
            gross += total;
            note(order, "Store · ₹" + rs(total) + " · " + r.get("financial_status"));
            if ("cod".equals(r.get("payment_method"))) checkCod(order, total, r, cod.get(order), cutoff);
            else checkPrepaid(
                order,
                total,
                paid.getOrDefault(order, List.of()),
                returnedByPayment,
                failed.getOrDefault(order, "")
            );
        }
    }

    private void reconcileBank() {
        for (var entry : batches.entrySet()) {
            String ref = entry.getKey(),
                batch = batchIds.get(ref);
            long bank = credits.getOrDefault(ref, 0L),
                delta = entry.getValue() - bank;
            received += bank;
            if (delta != 0) {
                note(batch, batchSizes.get(ref) + " settlement items · " + ref);
                note(batch, "Net payout · ₹" + rs(entry.getValue()));
                note(batch, "Bank credit · ₹" + rs(bank));
                flag(
                    bank == 0 ? "MISSING_BANK_CREDIT" : "BANK_AMOUNT_MISMATCH",
                    "",
                    batch,
                    delta,
                    ref + " expected ₹" + rs(entry.getValue()) + " but bank credited ₹" + rs(bank) + ".",
                    "Trace the UTR with the bank and payout provider.",
                    delta
                );
            }
        }
    }

    private Report finish() {
        issues.sort(
            Comparator.comparingLong(Finding::amount).reversed().thenComparing(Finding::order_id)
        );
        long gap = issues.stream().mapToLong(Finding::bankGap).sum();
        return new Report(
            month.toString(),
            cutoff.toString(),
            orders.size(),
            gross + extra - fees - returned - disputes,
            received,
            transit,
            gap,
            gross,
            fees,
            returned,
            disputes,
            extra,
            issues,
            evidence,
            cashfreeDays
        );
    }

    String bankLine(String ref) {
        return (
            ref + " · batch ₹" + rs(batches.get(ref)) + " · bank ₹" + rs(credits.getOrDefault(ref, 0L))
        );
    }

    private void checkCod(String order, long total, CSVRecord sale, CSVRecord remit, LocalDate cutoff) {
        var due = OffsetDateTime.parse(sale.get("delivered_at"))
            .atZoneSameInstant(IST)
            .toLocalDate()
            .plusDays(COD_DAYS);
        note(order, "Courier due " + due);
        if (remit == null) {
            if (due.isAfter(cutoff)) transit += total;
            else flag(
                "COD_OVERDUE",
                order,
                "",
                total,
                "No remittance by the ten-day deadline of " + due + ".",
                "Request remittance proof from the courier.",
                total
            );
        } else {
            long sent = money(remit.get("remitted_amount")),
                delta = total - sent;
            String awb = id(remit.get("awb"));
            note(
                order,
                remit.get("courier") +
                    " · " +
                    awb +
                    " · collected ₹" +
                    remit.get("cod_collected") +
                    " · sent ₹" +
                    rs(sent)
            );
            note(order, bankLine(remit.get("remittance_ref")));
            flag(
                delta > 0 ? "COD_SHORT_REMITTANCE" : "COD_OVERPAYMENT",
                order,
                awb,
                delta,
                "Courier remitted ₹" + rs(sent) + " against ₹" + rs(total) + " due.",
                "Reconcile the airway bill with the courier.",
                delta
            );
        }
    }

    private void checkPrepaid(
        String order,
        long total,
        List<Payment> list,
        Map<String, Long> refunds,
        String failed
    ) {
        if (list.isEmpty()) {
            flag(
                "PAID_WITHOUT_CAPTURE",
                order,
                failed,
                total,
                "Store shows payment but no successful capture exists.",
                "Verify the gateway receipt with operations.",
                total
            );
            return;
        }
        // Keep an unrefunded capture as the sale when a second charge was reversed.
        var primary = list
            .stream()
            .filter(p -> refunds.getOrDefault(p.id, 0L) < p.amount)
            .findFirst()
            .orElse(list.getFirst());
        long delta = total - primary.amount;
        flag(
            "PAYMENT_AMOUNT_MISMATCH",
            order,
            primary.id,
            delta,
            "Order was ₹" + rs(total) + " but capture was ₹" + rs(primary.amount) + ".",
            "Compare checkout and gateway amounts.",
            delta
        );
        for (var p : list)
            if (p != primary) {
                extra += p.amount;
                long left = p.amount - refunds.getOrDefault(p.id, 0L);
                if (left > 0) flag(
                    "DUPLICATE_PAYMENT",
                    order,
                    p.id,
                    left,
                    "A second capture remains unreversed for this order.",
                    "Confirm both captures before refunding the excess.",
                    0
                );
            }
    }
}
