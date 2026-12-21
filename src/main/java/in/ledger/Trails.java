package in.ledger;

import static in.ledger.Ledger.*;

import java.io.IOException;
import java.util.*;
import org.apache.commons.csv.CSVRecord;

/** Snapshot index for source drill-down. Bank amounts are always for the entire transfer. */
final class Trails {

    record Stage(String title, String source, Long amount, String tone, Map<String, String> fields) {}

    record Result(String key, List<Stage> steps, List<String> notes) {}

    private final Report report;
    private final Map<String, List<Stage>> steps = new HashMap<>();
    private final Map<String, String> aliases = new HashMap<>(),
        routes = new HashMap<>(),
        batchRefs = new HashMap<>();
    private final Map<String, Long> credits = new HashMap<>(),
        expected = new HashMap<>();
    private final Map<String, List<Stage>> bank = new HashMap<>(),
        items = new HashMap<>();
    private final Map<String, Set<String>> refs = new HashMap<>();
    private final Map<String, Long> totals = new TreeMap<>();

    private static String normalized(String value) {
        return value.strip().toLowerCase(Locale.ROOT);
    }

    private void alias(String ref, String key) {
        aliases.put(normalized(ref), key);
    }

    private static Stage row(String title, String file, Long amount, String tone, CSVRecord row) {
        var fields = new LinkedHashMap<>(row.toMap());
        fields.remove("customer_email");
        return new Stage(
            title,
            file + ".csv · row " + (row.getRecordNumber() + 1),
            amount,
            tone,
            fields
        );
    }

    private void add(String key, Stage stage) {
        steps.computeIfAbsent(key, x -> new ArrayList<>()).add(stage);
        alias(key, key);
    }

    private void batch(String ref, String id, String provider, String order, Stage item) {
        alias(ref, id);
        alias(id, id);
        routes.put(id, provider);
        batchRefs.put(id, ref);
        expected.merge(ref, item.amount(), Long::sum);
        items.computeIfAbsent(ref, x -> new ArrayList<>()).add(item);
        if (order != null) refs.computeIfAbsent(order, x -> new LinkedHashSet<>()).add(ref);
    }

    Trails(Map<String, String> files, Report report) throws IOException {
        this.report = report;
        for (var r : rows(files, "store_orders")) {
            String order = r.get("order_id");
            routes.put(order, r.get("payment_method").equals("cod") ? "COD" : r.get("gateway"));
            add(order, row("Order placed", "store_orders", money(r.get("total")), "plain", r));
        }
        for (boolean razor : new boolean[] { true, false }) {
            String gateway = razor ? "razorpay" : "cashfree";
            for (var r : rows(files, gateway + "_payments")) {
                String order = r.get(razor ? "order_receipt" : "order_id"),
                    pid = r.get(razor ? "id" : "cf_payment_id");
                alias(pid, order);
                routes.put(order, gateway);
                boolean ok = r
                    .get(razor ? "status" : "payment_status")
                    .equals(razor ? "captured" : "SUCCESS");
                add(
                    order,
                    row(
                        ok ? "Payment captured" : "Attempt failed",
                        gateway + "_payments",
                        units(r, razor, "amount", "payment_amount"),
                        ok ? "ok" : "bad",
                        r
                    )
                );
            }
        }
        for (var r : rows(files, "refunds")) {
            String order = r.get("order_id");
            alias(r.get("refund_id"), order);
            boolean ok = "processed".equals(r.get("status"));
            add(
                order,
                row(
                    ok ? "Refund processed" : "Refund failed",
                    "refunds",
                    money(r.get("amount")),
                    ok ? "ok" : "bad",
                    r
                )
            );
        }
        for (var r : rows(files, "chargebacks")) {
            String key = aliases.get(normalized(r.get("payment_id")));
            if (
                key == null ||
                java.time.LocalDate.parse(r.get("opened_at")).isAfter(
                    java.time.LocalDate.parse(report.cutoff())
                )
            ) continue;
            alias(r.get("dispute_id"), key);
            add(
                key,
                row("Dispute · " + r.get("status"), "chargebacks", money(r.get("amount")), "plain", r)
            );
        }
        for (boolean razor : new boolean[] { true, false }) {
            String gateway = razor ? "razorpay" : "cashfree";
            for (var r : rows(files, gateway + "_settlements")) {
                String ref = r.get(razor ? "utr" : "utr_no"),
                    entity = r.get(razor ? "entity_id" : "reference_id"),
                    order = aliases.get(normalized(entity));
                long net =
                    units(r, razor, "amount", "amount") -
                    units(r, razor, "fee", "service_charge") -
                    units(r, razor, "tax", "service_tax");
                var line = row("Net settlement item", gateway + "_settlements", net, "plain", r);
                batch(ref, r.get("settlement_id"), gateway, order, line);
                if (order != null) add(order, line);
            }
        }
        for (var r : rows(files, "cod_remittances")) {
            String order = r.get("order_id"),
                ref = r.get("remittance_ref");
            alias(r.get("awb"), order);
            long collected = money(r.get("cod_collected")),
                sent = money(r.get("remitted_amount"));
            add(order, row("Cash collected", "cod_remittances", collected, "ok", r));
            var line = row(
                r.get("courier") + " remitted",
                "cod_remittances",
                sent,
                sent == collected ? "ok" : "bad",
                r
            );
            add(order, line);
            batch(ref, ref, "COD", order, line);
        }
        for (var r : rows(files, "bank_statement")) {
            var parts = r.get("narration").split("/");
            if (
                parts.length < 2 ||
                !Set.of("NEFT", "IMPS").contains(parts[0]) ||
                !expected.containsKey(parts[1]) ||
                r.get("credit").isBlank()
            ) continue;
            long amount = money(r.get("credit"));
            credits.merge(parts[1], amount, Long::sum);
            bank.computeIfAbsent(parts[1], x -> new ArrayList<>()).add(
                row("Bank credit", "bank_statement", amount, "ok", r)
            );
        }
        for (var entry : batchRefs.entrySet())
            totals.merge(
                routes.get(entry.getKey()),
                credits.getOrDefault(entry.getValue(), 0L),
                Long::sum
            );
        for (var f : report.issues()) {
            String id = f.order_id().isBlank() ? f.payment_id() : f.order_id();
            if (!f.payment_id().isBlank()) alias(f.payment_id(), id);
            alias(id, id);
        }
    }

    Map<String, Long> totals() {
        return totals;
    }

    Map<String, String> routes() {
        var result = new HashMap<String, String>();
        for (var f : report.issues()) {
            String key = f.order_id().isBlank() ? f.payment_id() : f.order_id();
            result.put(key, routes.getOrDefault(key, "Other"));
        }
        return result;
    }

    private void transfer(List<Stage> result, String ref) {
        long amount = expected.get(ref),
            credited = credits.getOrDefault(ref, 0L);
        var fields = Map.of(
            "transfer_reference",
            ref,
            "items",
            items.get(ref).size() + "",
            "bank_total",
            rs(credited),
            "difference",
            rs(amount - credited)
        );
        result.add(new Stage("Full batch due", "Settlement sum", amount, "plain", fields));
        result.addAll(bank.getOrDefault(ref, List.of()));
        result.add(
            new Stage(
                !credits.containsKey(ref)
                    ? "No matching credit"
                    : amount == credited
                      ? "Batch verified"
                      : "Batch difference",
                "Bank match",
                credited,
                amount == credited ? "ok" : "bad",
                fields
            )
        );
    }

    Result find(String query) {
        String id = aliases.getOrDefault(normalized(query), query.strip());
        var result = new ArrayList<>(steps.getOrDefault(id, List.of()));
        if (batchRefs.containsKey(id)) {
            String ref = batchRefs.get(id);
            transfer(result, ref);
            result.addAll(items.get(ref));
        } else for (String ref : refs.getOrDefault(id, Set.of())) transfer(result, ref);
        return new Result(id, result, report.evidence().getOrDefault(id, List.of()));
    }
}
