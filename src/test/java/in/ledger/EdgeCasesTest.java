package in.ledger;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class EdgeCasesTest {

    static List<Event> archive;
    Map<String, String> files;

    @BeforeAll
    static void loadArchive() throws Exception {
        archive = App.archive(new ObjectMapper());
    }

    @BeforeEach
    void freshFiles() throws Exception {
        files = App.sample();
    }

    Ledger.Report run() throws Exception {
        return new Ledger().run(files, archive);
    }

    void change(String file, String oldText, String replacement) {
        assertTrue(files.get(file).contains(oldText));
        files.compute(file, (name, s) -> s.replace(oldText, replacement));
    }

    @Test
    void moneyIsExact() {
        assertEquals(10001, Ledger.money("100.01"));
        assertThrows(ArithmeticException.class, () -> Ledger.money("0.001"));
    }

    @Test
    void identifiersCannotBecomeSpreadsheetFormulas() {
        for (String text : List.of("=SUM(A1)", "+1", "-3", "@cell", "\tX"))
            assertThrows(IllegalArgumentException.class, () -> Ledger.id(text));
        assertEquals("027679918244", Ledger.id("027679918244"));
    }

    @Test
    void changedSettlementLineProducesTwoOffsets() throws Exception {
        change("razorpay_settlements", "pay_vGJfgEJehwGWat,49900", "pay_vGJfgEJehwGWat,49899");
        var report = run();
        assertTrue(
            report
                .issues()
                .stream()
                .anyMatch(f -> f.issue_type().equals("SETTLEMENT_ITEM_MISMATCH") && f.bankGap() == 1)
        );
        assertEquals(report.expected(), report.received() + report.transit() + report.gap());
    }

    @Test
    void pendingCheckoutIsNotPaid() throws Exception {
        change(
            "store_orders",
            "363.10,prepaid,razorpay,paid,fulfilled,delivered",
            "363.10,prepaid,razorpay,pending,unfulfilled,pending"
        );
        assertFalse(
            run()
                .issues()
                .stream()
                .anyMatch(f -> f.order_id().equals("PG104737"))
        );
    }

    @Test
    void unrelatedBankCreditDoesNotIncreaseReceipts() throws Exception {
        files.compute(
            "bank_statement",
            (k, v) -> v.stripTrailing() + "\n09-Dec-2026,NEFT/OTHER/RENT,100.00,,0.00\n"
        );
        assertEquals(508472013, run().received());
    }

    @Test
    void duplicateRefundIsRejected() {
        files.compute(
            "refunds",
            (k, v) -> v.stripTrailing() + "\n" + v.lines().skip(1).findFirst().orElseThrow()
        );
        assertThrows(IllegalArgumentException.class, this::run);
    }

    @Test
    void duplicateDisputeIsRejected() {
        files.compute(
            "chargebacks",
            (k, v) -> v.stripTrailing() + "\n" + v.lines().skip(1).findFirst().orElseThrow()
        );
        assertThrows(IllegalArgumentException.class, this::run);
    }

    @Test
    void unknownCurrencyIsRejected() {
        change("cashfree_payments", "INR,SUCCESS", "USD,SUCCESS");
        assertThrows(IllegalArgumentException.class, this::run);
    }

    @Test
    void unknownPaymentStateIsRejected() {
        change("razorpay_payments", "INR,captured", "INR,incomplete");
        assertThrows(IllegalArgumentException.class, this::run);
    }

    @Test
    void wonAndFutureDisputesAreExcluded() throws Exception {
        assertEquals(342100, run().disputes());
    }

    @Test
    void extraChargeReversalDoesNotBecomeAnOpenCase() throws Exception {
        assertFalse(
            run()
                .issues()
                .stream()
                .anyMatch(f -> f.order_id().equals("PG100140"))
        );
    }

    @Test
    void creditedBatchCanContainCourierShortfall() throws Exception {
        var report = run();
        var item = report
            .issues()
            .stream()
            .filter(f -> f.order_id().equals("PG102367"))
            .findFirst()
            .orElseThrow();
        assertEquals("027679918244", item.payment_id());
        assertEquals(10000, item.bankGap());
        assertTrue(
            report
                .evidence()
                .get("PG102367")
                .stream()
                .anyMatch(s -> s.contains("BLU-REM-70433"))
        );
    }

    @Test
    void signedDecemberRefundCanCloseNovemberFailure() throws Exception {
        var event = new Event(
            "new",
            "refund.processed",
            OffsetDateTime.parse("2026-12-03T00:00:00+05:30"),
            new Event.Data(
                "cashfree",
                "9639052986",
                "PG104189",
                new BigDecimal("1198.50"),
                "rfnd_sfGP2HF2pVsJ"
            )
        );
        var events = new ArrayList<>(archive);
        events.add(event);
        var report = new Ledger().run(files, events);
        assertFalse(
            report
                .issues()
                .stream()
                .anyMatch(f -> f.order_id().equals("PG104189") && f.issue_type().equals("REFUND_FAILED"))
        );
        assertEquals(report.expected(), report.received() + report.transit() + report.gap());
    }

    @Test
    void successWinsOverLateFailure() {
        var ledger = new Ledger();
        var month = YearMonth.of(2026, 11);
        var capture = archive.getFirst();
        var failed = new Event(
            "late",
            "payment.failed",
            capture.created_at().plusMinutes(2),
            capture.data()
        );
        for (var e : List.of(failed, capture, failed)) e.apply(ledger, month, month.atEndOfMonth());
        assertTrue(ledger.payments.get(capture.data().payment_id()).success());
        assertEquals(1, ledger.payments.size());
    }

    @Test
    void unavailableStatusDoesNotBecomeHealthy() {
        assertThrows(IllegalArgumentException.class, () ->
            CashfreeStatus.parse("<html>Not available</html>")
        );
    }

    @Test
    void providerDatesStayWithTheirOwnService() {
        var result = CashfreeStatus.parse(
            "<span>Payment Gateway</span><div>● 11/25/2026 Degraded for 1h:35m</div>" +
                "<span>Payouts</span><div>● 11/25/2026 Status OK</div><span>Secure ID</span>"
        );
        assertEquals("Status OK", result.get("Payouts").get("2026-11-25"));
        assertTrue(result.get("Payment Gateway").get("2026-11-25").startsWith("Degraded"));
    }
}
