package in.ledger;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
class WebhookController {

    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final String secret;

    WebhookController(JdbcTemplate db, ObjectMapper mapper, @Value("${WEBHOOK_SECRET:}") String secret) {
        this.db = db;
        this.mapper = mapper;
        this.secret = secret;
    }

    @PostMapping("/webhooks/payments")
    ResponseEntity<Void> hook(
        @RequestHeader("X-Event-Id") String id,
        @RequestHeader("X-Signature") String signature,
        jakarta.servlet.http.HttpServletRequest request
    ) throws Exception {
        if (secret.isBlank()) return ResponseEntity.status(503).build();
        byte[] body = request.getInputStream().readNBytes(16385);
        if (body.length > 16384) return ResponseEntity.status(413).build();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
        if (
            !signature.matches("[a-fA-F0-9]{64}") ||
            !MessageDigest.isEqual(mac.doFinal(body), HexFormat.of().parseHex(signature))
        ) return ResponseEntity.status(401).build();
        try {
            Event e = mapper.readValue(body, Event.class);
            e.validate();
            if (!id.equals(e.id())) return ResponseEntity.badRequest().build();
        } catch (Exception bad) {
            return ResponseEntity.badRequest().build();
        }
        String raw = new String(body, UTF_8);
        try {
            db.update("insert into hooks(event_id,body) values(?,?)", id, raw);
        } catch (DuplicateKeyException duplicate) {
            var old = db.queryForObject("select body from hooks where event_id=?", String.class, id);
            if (!mapper.readTree(raw).equals(mapper.readTree(old))) return ResponseEntity.status(
                409
            ).build();
        }
        return ResponseEntity.ok().build();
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
        return Map.of("count", count(), "latest", latest);
    }
}
