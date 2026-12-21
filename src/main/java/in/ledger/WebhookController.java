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

    private ResponseEntity<Void> log(int code, String outcome, String reference) {
        db.update(
            "insert into delivery_log(outcome,reference,recorded) values(?,?,?)",
            outcome,
            reference,
            java.time.Instant.now().toString()
        );
        return ResponseEntity.status(code).build();
    }

    @PostMapping("/webhooks/payments")
    ResponseEntity<Void> hook(
        @RequestHeader(defaultValue = "", value = "X-Event-Id") String id,
        @RequestHeader(defaultValue = "", value = "X-Signature") String signature,
        jakarta.servlet.http.HttpServletRequest request
    ) throws Exception {
        if (secret.isBlank()) return ResponseEntity.status(503).build();
        byte[] body = request.getInputStream().readNBytes(16385);
        if (body.length > 16384) return log(413, "Too large", "");
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
        if (
            !signature.matches("[a-fA-F0-9]{64}") ||
            !MessageDigest.isEqual(mac.doFinal(body), HexFormat.of().parseHex(signature))
        ) return log(401, "Invalid signature", "");
        try {
            Event e = mapper.readValue(body, Event.class);
            e.validate();
            if (!id.equals(e.id())) return log(400, "Invalid payload", "");
        } catch (Exception bad) {
            return log(400, "Invalid payload", "");
        }
        String raw = new String(body, UTF_8);
        try {
            db.update("insert into hooks(event_id,body) values(?,?)", id, raw);
        } catch (DuplicateKeyException duplicate) {
            var old = db.queryForObject("select body from hooks where event_id=?", String.class, id);
            if (!mapper.readTree(raw).equals(mapper.readTree(old))) return log(409, "ID conflict", id);
            return log(200, "Duplicate", id);
        }
        return ResponseEntity.ok().build();
    }
}
