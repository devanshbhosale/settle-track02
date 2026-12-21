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
    private Instant reconciled;
    private Trails trails;
    private String snapshot;
    private String importVersion = UUID.randomUUID().toString();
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
        cached = calculate(files);
        trails = new Trails(files, cached);
        snapshot = UUID.randomUUID().toString();
        reconciled = Instant.now();
        revision = current;
        return cached;
    }

    private Ledger.Report calculate(Map<String, String> files) throws IOException {
        if (demo == null) demo = sample();
        boolean sampleOrders = files
            .get("store_orders")
            .lines()
            .toList()
            .equals(demo.get("store_orders").lines().toList());
        var events = sampleOrders ? archive(mapper) : new ArrayList<Event>();
        for (String body : db.queryForList("select body from hooks order by event_id", String.class))
            events.add(mapper.readValue(body, Event.class));
        return new Ledger().run(files, events);
    }

    @GetMapping("/api/desk")
    synchronized Map<String, Object> desk() throws IOException {
        var data = overview();
        return Map.of(
            "report",
            data,
            "at",
            reconciled,
            "snapshot",
            snapshot,
            "routes",
            trails.routes(),
            "totals",
            trails.totals()
        );
    }

    @GetMapping("/api/trail")
    synchronized Object trail(@RequestParam String query) throws IOException {
        report();
        return trails.find(query);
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

    private record Upload(Map<String, String> files, Map<String, Integer> sizes, Ledger.Report report) {}

    @PostMapping("/api/import/preview")
    synchronized Object preview(
        @RequestHeader("X-Import-Key") String key,
        @RequestParam("files") MultipartFile[] uploads
    ) throws IOException {
        var before = report();
        var upload = validateUpload(key, uploads);
        var next = upload.report();
        var ids = before
            .issues()
            .stream()
            .map(f -> Cases.key(before, f))
            .toList();
        var added = next
            .issues()
            .stream()
            .filter(f -> !ids.contains(Cases.key(next, f)))
            .toList();
        return Map.of(
            "month",
            next.month(),
            "orders",
            next.orders(),
            "sizes",
            upload.sizes(),
            "issues",
            next.issues().size(),
            "added",
            added.size(),
            "removed",
            ids.size() - next.issues().size() + added.size(),
            "expected",
            next.expected(),
            "received",
            next.received(),
            "transit",
            next.transit(),
            "gap",
            next.gap()
        );
    }

    @PostMapping("/api/import")
    synchronized void upload(
        @RequestHeader("X-Import-Key") String key,
        @RequestParam("files") MultipartFile[] uploads,
        @RequestHeader(value = "If-Match", required = false) String expectedSnapshot
    ) throws IOException {
        report();
        if (
            expectedSnapshot != null && !expectedSnapshot.equals(snapshot)
        ) throw new ResponseStatusException(HttpStatus.CONFLICT);
        var files = validateUpload(key, uploads).files();
        tx.executeWithoutResult(status -> {
            db.update("delete from reports");
            files.forEach((name, body) ->
                db.update("insert into reports(name,body) values(?,?)", name, body)
            );
        });
        cached = null;
        importVersion = UUID.randomUUID().toString();
    }

    private Upload validateUpload(String key, MultipartFile[] uploads) {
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
            var sizes = new LinkedHashMap<String, Integer>();
            for (String name : Ledger.FILES) {
                sizes.put(name, Ledger.rows(files, name).size());
                var expected = Ledger.headers(sampleFiles.get(name));
                if (
                    !Ledger.headers(files.get(name)).containsAll(expected)
                ) throw new IllegalArgumentException(name);
            }
            return new Upload(files, sizes, calculate(files));
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY);
        }
    }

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
        var counts = new HashMap<String, Long>();
        db.query("select outcome,count(*) from delivery_log group by outcome", rs -> {
            counts.put(rs.getString(1), rs.getLong(2));
        });
        var log = db.query(
            "select outcome,reference,recorded from delivery_log order by seq desc limit 30",
            (rs, i) -> Map.of("outcome", rs.getString(1), "id", rs.getString(2), "time", rs.getString(3))
        );
        var recent = db.query(
            "select event_id,arrived from hooks order by arrived desc,event_id desc limit 30",
            (rs, i) ->
                Map.of(
                    "outcome",
                    "Accepted",
                    "id",
                    rs.getString(1),
                    "time",
                    rs.getTimestamp(2).toInstant().toString()
                )
        );
        log.addAll(recent);
        log.sort(
            Comparator.comparing((Map<String, String> m) -> Instant.parse(m.get("time"))).reversed()
        );
        return Map.of(
            "count",
            count(),
            "latest",
            latest,
            "version",
            importVersion,
            "counts",
            counts,
            "log",
            log.stream().limit(30).toList()
        );
    }
}
