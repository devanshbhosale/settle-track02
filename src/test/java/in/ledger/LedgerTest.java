package in.ledger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
        "spring.datasource.url=jdbc:h2:mem:unit;MODE=PostgreSQL",
        "WEBHOOK_SECRET=unit-test-only",
        "IMPORT_KEY=test-import",
    }
)
@AutoConfigureMockMvc
class LedgerTest {

    @Autowired
    ObjectMapper mapper;

    @Autowired
    MockMvc mvc;

    @Test
    void accountingIdentityAndExport() throws Exception {
        var r = new Ledger().run(App.sample(), App.archive(mapper));
        assertEquals(5000, r.orders());
        assertEquals(508472013, r.received());
        assertEquals(r.expected(), r.received() + r.transit() + r.gap());
        assertEquals(48, r.issues().size());
        assertEquals(
            Files.readString(Path.of("output/exceptions.csv")).replace("\r", ""),
            r.csv().replace("\r", "")
        );
        assertEquals(
            10000,
            r
                .issues()
                .stream()
                .filter(f -> f.order_id().equals("PG102367"))
                .findFirst()
                .orElseThrow()
                .amount()
        );
    }

    @Test
    void boundariesReversalsAndRetries() throws Exception {
        var events = App.archive(mapper);
        Collections.reverse(events);
        var r = new Ledger().run(App.sample(), events);
        assertFalse(
            r
                .issues()
                .stream()
                .anyMatch(f -> Set.of("PG100140", "PG101533", "PG120841").contains(f.order_id()))
        );
        assertEquals(
            4,
            r
                .issues()
                .stream()
                .filter(f -> f.issue_type().equals("DUPLICATE_PAYMENT"))
                .count()
        );
        assertEquals(
            5,
            r
                .issues()
                .stream()
                .filter(f -> f.issue_type().equals("PAID_WITHOUT_CAPTURE"))
                .count()
        );
        assertEquals(
            10,
            r
                .issues()
                .stream()
                .filter(f -> f.issue_type().equals("COD_OVERDUE"))
                .count()
        );
    }

    @Test
    void bankChangesFlowThrough() throws Exception {
        var data = App.sample();
        data.compute("bank_statement", (k, s) -> s.replace("23383.04", "23633.04"));
        var r = new Ledger().run(data, App.archive(mapper));
        assertEquals(47, r.issues().size());
        assertEquals(10152998, r.gap());
        assertEquals(r.expected(), r.received() + r.transit() + r.gap());
    }

    @Test
    void webhookAuthenticationAndReplay() throws Exception {
        var event = App.archive(mapper).getFirst();
        var raw = mapper.writeValueAsBytes(event);
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("unit-test-only".getBytes(UTF_8), "HmacSHA256"));
        var sig = HexFormat.of().formatHex(mac.doFinal(raw));
        for (int i = 0; i < 2; i++) mvc.perform(
            post("/webhooks/payments")
                .header("X-Event-Id", event.id())
                .header("X-Signature", sig)
                .content(raw)
        ).andExpect(status().isOk());
        mvc.perform(
            post("/webhooks/payments")
                .header("X-Event-Id", event.id())
                .header("X-Signature", sig)
                .content("{}")
        ).andExpect(status().isUnauthorized());
        mvc.perform(
            post("/webhooks/payments")
                .header("X-Event-Id", "other")
                .header("X-Signature", sig)
                .content(raw)
        ).andExpect(status().isBadRequest());
        var changed = mapper.writeValueAsBytes(
            new Event(event.id(), "payment.failed", event.created_at(), event.data())
        );
        mvc.perform(
            post("/webhooks/payments")
                .header("X-Event-Id", event.id())
                .header("X-Signature", signature(changed))
                .content(changed)
        ).andExpect(status().isConflict());
        mvc.perform(get("/api/events")).andExpect(jsonPath("$.count").value(1));
    }

    @Test
    void importIsGuardedAndAtomic() throws Exception {
        var f = new MockMultipartFile("files", "store_orders.csv", "text/csv", new byte[0]);
        mvc.perform(multipart("/api/import").file(f).header("X-Import-Key", "bad")).andExpect(
            status().isForbidden()
        );
        mvc.perform(multipart("/api/import").file(f).header("X-Import-Key", "test-import")).andExpect(
            status().isUnprocessableEntity()
        );
        mvc.perform(get("/api/report")).andExpect(jsonPath("$.orders").value(5000));
    }

    @Test
    void anotherMonthUsesItsOwnDatesAndSignedEvidence() throws Exception {
        var files = App.sample();
        // Reuse one supplied order and its capture, shifting only the reporting period.
        files.replaceAll((name, body) -> body.lines().findFirst().orElseThrow() + "\n");
        var order = App.sample().get("store_orders").lines().skip(1).findFirst().orElseThrow();
        files.put(
            "store_orders",
            files.get("store_orders") + order.replace("2026-11", "2027-01") + "\n"
        );
        var bank = App.sample().get("bank_statement").lines().skip(1).findFirst().orElseThrow();
        files.put(
            "bank_statement",
            files.get("bank_statement") + bank.replace("01-Nov-2026", "02-Jan-2027") + "\n"
        );
        var original = App.archive(mapper).getFirst();
        var next = new Event(
            original.id(),
            original.type(),
            original.created_at().plusMonths(2),
            original.data()
        );
        var r = new Ledger().run(files, List.of(original, next, next));
        assertEquals("2027-01", r.month());
        assertEquals(1, r.orders());
        assertEquals(79920, r.transit());
        assertEquals(0, r.received());
        assertTrue(r.issues().isEmpty());
        files.put("bank_statement", files.get("bank_statement").replace("02-Jan", "04-Jan"));
        var overdue = new Ledger().run(files, List.of(next));
        assertEquals("UNSETTLED_PAYMENT", overdue.issues().getFirst().issue_type());
        assertEquals(overdue.expected(), overdue.gap());
    }

    @Test
    void oversizedDeliveryStopsBeforeParsing() throws Exception {
        mvc.perform(
            post("/webhooks/payments")
                .header("X-Event-Id", "large")
                .header("X-Signature", "00")
                .content(new byte[16385])
        ).andExpect(status().isPayloadTooLarge());
    }

    @Test
    void signedMalformedJsonReturnsBadRequest() throws Exception {
        byte[] body = "{".getBytes(UTF_8);
        mvc.perform(
            post("/webhooks/payments")
                .header("X-Event-Id", "bad")
                .header("X-Signature", signature(body))
                .content(body)
        ).andExpect(status().isBadRequest());
    }

    private String signature(byte[] body) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("unit-test-only".getBytes(UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }

    @Test
    void invalidReplacementLeavesPreviousSnapshotAvailable() throws Exception {
        var files = App.sample();
        upload(files, 200);
        files.put("bank_statement", "date,credit\n09-Dec-2026,100\n");
        upload(files, 422);
        mvc.perform(get("/api/report"))
            .andExpect(jsonPath("$.received").value(508472013))
            .andExpect(jsonPath("$.issues.length()").value(48));
    }

    private void upload(Map<String, String> files, int expected) throws Exception {
        var request = multipart("/api/import");
        files.forEach((name, body) ->
            request.file(new MockMultipartFile("files", name + ".csv", "text/csv", body.getBytes(UTF_8)))
        );
        mvc.perform(request.header("X-Import-Key", "test-import")).andExpect(status().is(expected));
    }
}
