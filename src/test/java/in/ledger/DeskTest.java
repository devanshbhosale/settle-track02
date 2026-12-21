package in.ledger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
        "spring.datasource.url=jdbc:h2:mem:desk;MODE=PostgreSQL",
        "WEBHOOK_SECRET=unit-test-only",
        "IMPORT_KEY=test-import",
    }
)
@AutoConfigureMockMvc
class DeskTest {

    @Autowired
    App app;

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @Test
    void batchHasRealSourceRecords() throws Exception {
        mvc.perform(get("/api/trail").param("query", "utr231010945975"))
            .andExpect(jsonPath("$.steps.length()").value(76))
            .andExpect(jsonPath("$.steps[1].title").value("No matching credit"));
    }

    @Test
    void airwayBillLeadsToBatchNotIndividualBankCredit() throws Exception {
        mvc.perform(get("/api/trail").param("query", "027679918244"))
            .andExpect(jsonPath("$.key").value("PG102367"))
            .andExpect(jsonPath("$.steps[0].fields.customer_email").doesNotExist())
            .andExpect(jsonPath("$.steps[2].amount").value(44900))
            .andExpect(jsonPath("$.steps[3].amount").value(1795920));
    }

    private void update(
        Cookie cookie,
        String id,
        int rev,
        String state,
        String note,
        int code
    ) throws Exception {
        mvc.perform(
            post("/api/cases")
                .cookie(cookie)
                .contentType("application/json")
                .content(mapper.writeValueAsBytes(new Cases.Change(id, rev, state, note)))
        ).andExpect(status().is(code));
    }

    @Test
    void workflowPreservesOriginalAndIsolatesBrowsers() throws Exception {
        var r = app.report();
        String key = Cases.key(r, r.issues().getFirst());
        var cookie = new Cookie("desk", UUID.randomUUID().toString());
        update(cookie, key, 0, "Investigating", "Called provider", 200);
        update(cookie, key, 0, "Resolved", "Stale browser", 409);
        update(cookie, key, 1, "Resolved", "", 422);
        update(cookie, key, 1, "Resolved", "Matched transfer", 200);
        update(cookie, key, 2, "Open", "Recheck statement", 200);
        mvc.perform(get("/api/cases").cookie(cookie)).andExpect(jsonPath("$.length()").value(3));
        mvc.perform(get("/api/cases")).andExpect(jsonPath("$.length()").value(0));
        assertEquals(r.csv(), app.report().csv());
    }

    @Test
    void previewDoesNotCommitAndStaleCommitFails() throws Exception {
        var data = App.sample();
        data.compute("bank_statement", (k, s) -> s.replace("23383.04", "23633.04"));
        for (String endpoint : List.of("/api/import/preview", "/api/import")) {
            var request = multipart(endpoint);
            data.forEach((name, body) ->
                request.file(
                    new MockMultipartFile(
                        "files",
                        name + ".csv",
                        "text/csv",
                        body.getBytes(StandardCharsets.UTF_8)
                    )
                )
            );
            var result = mvc.perform(
                request.header("X-Import-Key", "test-import").header("If-Match", "obsolete")
            );
            if (endpoint.endsWith("preview")) result
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issues").value(47))
                .andExpect(jsonPath("$.removed").value(1));
            else result.andExpect(status().isConflict());
            assertEquals(48, app.report().issues().size());
        }
    }

    @Test
    void rejectedDeliveryStoresNoUntrustedPayload() throws Exception {
        mvc.perform(
            post("/webhooks/payments")
                .content("forged")
                .header("X-Event-Id", "untrusted")
                .header("X-Signature", "abc")
        ).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/events"))
            .andExpect(jsonPath("$.log[0].id").value(""))
            .andExpect(jsonPath("$.log[0].outcome").value("Invalid signature"));
    }
}
