package in.ledger;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.*;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/cases")
class Cases {

    private final JdbcTemplate db;
    private final App app;

    Cases(JdbcTemplate db, App app) {
        this.db = db;
        this.app = app;
    }

    record Change(String ticket, int revision, String state, String note) {}

    record Entry(String ticket, int revision, String state, String note, String time) {}

    static String key(Ledger.Report report, Ledger.Finding f) {
        return String.join(
            "|",
            report.month(),
            f.issue_type(),
            f.order_id(),
            f.payment_id(),
            Long.toString(f.amount())
        );
    }

    @GetMapping
    List<Entry> history(
        @CookieValue(name = "desk", required = false) UUID workspace,
        HttpServletResponse response
    ) throws IOException {
        response.setHeader("Cache-Control", "private, no-store");
        if (workspace == null) {
            workspace = UUID.randomUUID();
            response.addHeader(
                "Set-Cookie",
                ResponseCookie.from("desk", workspace.toString())
                    .httpOnly(true)
                    .secure(System.getenv("RENDER") != null)
                    .sameSite("Strict")
                    .path("/api/cases")
                    .maxAge(Duration.ofDays(30))
                    .build()
                    .toString()
            );
            return List.of();
        }
        return db.query(
            "select ticket,revision,state,note,recorded from case_updates where workspace=? and ticket like ? order by revision",
            (rs, i) ->
                new Entry(
                    rs.getString(1),
                    rs.getInt(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5)
                ),
            workspace.toString(),
            app.report().month() + "|%"
        );
    }

    @PostMapping(consumes = "application/json")
    synchronized Entry update(
        @CookieValue("desk") UUID workspace,
        @RequestBody Change edit
    ) throws IOException {
        String note = Objects.toString(edit.note(), "").strip();
        if (
            edit.state() == null ||
            !Set.of("Open", "Investigating", "Resolved").contains(edit.state()) ||
            note.length() > 1500
        ) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var current = app.report();
        if (
            current
                .issues()
                .stream()
                .noneMatch(f -> key(current, f).equals(edit.ticket()))
        ) throw new ResponseStatusException(HttpStatus.CONFLICT);
        var previous = db.query(
            "select revision,state from case_updates where workspace=? and ticket=? order by revision desc limit 1",
            (rs, i) -> new Change(edit.ticket(), rs.getInt(1), rs.getString(2), ""),
            workspace.toString(),
            edit.ticket()
        );
        var last = previous.isEmpty() ? new Change(edit.ticket(), 0, "Open", "") : previous.getFirst();
        if (last.revision() != edit.revision()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        if (
            note.isBlank() &&
            (last.state().equals(edit.state()) ||
                "Resolved".equals(edit.state()) ||
                "Resolved".equals(last.state()))
        ) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY);
        var entry = new Entry(
            edit.ticket(),
            edit.revision() + 1,
            edit.state(),
            note,
            Instant.now().toString()
        );
        try {
            db.update(
                "insert into case_updates(workspace,ticket,revision,state,note,recorded) values(?,?,?,?,?,?)",
                workspace.toString(),
                entry.ticket(),
                entry.revision(),
                entry.state(),
                entry.note(),
                entry.time()
            );
        } catch (DuplicateKeyException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        return entry;
    }
}
