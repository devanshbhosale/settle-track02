package in.ledger;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication
@RestController
public class App {

    public static void main(String[] args) {
        SpringApplication.run(App.class, args);
    }

    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;

    @Value("${IMPORT_KEY:}")
    String importKey;

    private Ledger.Report cached;
    private long revision = -1;
    private Map<String, String> demo;

    public App(JdbcTemplate db, ObjectMapper mapper, TransactionTemplate tx) {
        this.db = db;
        this.mapper = mapper;
        this.tx = tx;
    }

    static Map<String, String> sample() throws IOException {
        var files = new HashMap<String, String>();
        for (String name : Ledger.FILES)
            files.put(name, new ClassPathResource("data/" + name + ".csv").getContentAsString(UTF_8));
        return files;
    }

    // Offline evidence from the supplied challenge archive. Never exposed as an unsigned HTTP ingestion route.
    static ArrayList<Event> archive(ObjectMapper mapper) throws IOException {
        var events = new ArrayList<Event>();
        try (
            var lines = new BufferedReader(
                new InputStreamReader(
                    new ClassPathResource("data/webhook_events.jsonl").getInputStream(),
                    UTF_8
                )
            )
        ) {
            for (String line; (line = lines.readLine()) != null; ) {
                var node = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(line);
                var event = new Event(
                    "archive-" + events.size(),
                    node.remove("event").asText(),
                    OffsetDateTime.parse(node.remove("at").asText()),
                    mapper.treeToValue(node, Event.Data.class)
                );
                event.validate();
                events.add(event);
            }
        }
        return events;
    }

    synchronized Ledger.Report report() throws IOException {
        long current = db.queryForObject("select count(*) from hooks", Long.class);
        if (cached != null && revision == current) return cached;
        var files = new HashMap<String, String>();
        db.query("select name,body from reports", rs -> {
            files.put(rs.getString(1), rs.getString(2));
        });
        if (demo == null) demo = sample();
        if (files.isEmpty()) files.putAll(demo);
        boolean sampleOrders = files
            .get("store_orders")
            .lines()
            .toList()
            .equals(demo.get("store_orders").lines().toList());
        var events = sampleOrders ? archive(mapper) : new ArrayList<Event>();
        for (String body : db.queryForList("select body from hooks order by event_id", String.class))
            events.add(mapper.readValue(body, Event.class));
        cached = new Ledger().run(files, events);
        revision = current;
        return cached;
    }

    @GetMapping("/api/report")
    Ledger.Report overview() throws IOException {
        var r = report();
        var evidence = new HashMap<String, List<String>>();
        for (var f : r.issues()) {
            var key = f.order_id().isEmpty() ? f.payment_id() : f.order_id();
            evidence.put(key, r.evidence().getOrDefault(key, List.of()));
        }
        return new Ledger.Report(
            r.month(),
            r.cutoff(),
            r.orders(),
            r.expected(),
            r.received(),
            r.transit(),
            r.gap(),
            r.gross(),
            r.fees(),
            r.refunds(),
            r.disputes(),
            r.extra(),
            r.issues(),
            evidence,
            r.cashfreeDays()
        );
    }

    @GetMapping("/api/orders/{key}")
    List<String> order(@PathVariable String key) throws IOException {
        return report().evidence().getOrDefault(key, List.of());
    }

    @GetMapping(value = "/api/exceptions.csv", produces = "text/csv;charset=UTF-8")
    ResponseEntity<String> export() throws IOException {
        return ResponseEntity.ok()
            .header("Content-Disposition", "attachment; filename=exceptions.csv")
            .body(report().csv());
    }

    @PostMapping("/api/import")
    synchronized void upload(
        @RequestHeader("X-Import-Key") String key,
        @RequestParam("files") MultipartFile[] uploads
    ) {
        if (
            importKey.isBlank() || !MessageDigest.isEqual(importKey.getBytes(UTF_8), key.getBytes(UTF_8))
        ) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var files = new HashMap<String, String>();
        try {
            for (var f : uploads) {
                String name = f.getOriginalFilename();
                if (name == null || !name.endsWith(".csv")) throw new IllegalArgumentException();
                name = name.substring(0, name.length() - 4);
                if (
                    !Ledger.FILES.contains(name) ||
                    files.put(name, new String(f.getBytes(), UTF_8)) != null
                ) throw new IllegalArgumentException();
            }
            if (files.size() != Ledger.FILES.size()) throw new IllegalArgumentException();
            var sampleFiles = sample();
            for (String name : Ledger.FILES) {
                var expected = Ledger.headers(sampleFiles.get(name));
                if (
                    !Ledger.headers(files.get(name)).containsAll(expected)
                ) throw new IllegalArgumentException(name);
            }
            new Ledger().run(files, List.of());
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY);
        }
        tx.executeWithoutResult(status -> {
            db.update("delete from reports");
            files.forEach((name, body) ->
                db.update("insert into reports(name,body) values(?,?)", name, body)
            );
        });
        cached = null;
        importVersion++;
    }

    private volatile long importVersion;

    long count() {
        return db.queryForObject("select count(*) from hooks", Long.class);
    }

    @GetMapping("/api/events")
    Map<String, Object> feed() throws IOException {
        var latest = new ArrayList<Event>();
        for (var body : db.queryForList(
            "select body from hooks order by arrived desc,event_id desc limit 8",
            String.class
        ))
            latest.add(mapper.readValue(body, Event.class));
        return Map.of("count", count(), "latest", latest, "version", importVersion);
    }
}
