package in.ledger;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Provider context only. No order, payment or reviewer data leaves the service. */
@RestController
class CashfreeStatus {

    private static final URI SOURCE = URI.create("https://statuspage.cashfree.com/");
    private static final Pattern COMPONENT = Pattern.compile(
        "<span>(Payment Gateway|Payouts|Secure ID|Merchant Dashboard)</span>"
    );
    private static final Pattern DAY = Pattern.compile(
        "●\\s*(\\d{1,2}/\\d{1,2}/\\d{4})\\s+([^<]{1,80})<"
    );
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern(
        "M/d/uuuu"
    ).withResolverStyle(java.time.format.ResolverStyle.STRICT);

    record History(Instant fetchedAt, Map<String, Map<String, String>> services, boolean stale) {}

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .build();
    private History cached;
    private Instant nextAttempt = Instant.EPOCH;

    static Map<String, Map<String, String>> parse(String html) {
        var result = new LinkedHashMap<String, Map<String, String>>();
        var components = COMPONENT.matcher(html);
        var days = DAY.matcher(html);
        String service = "";
        int start = 0;
        while (components.find()) {
            if (!service.isBlank()) {
                var records = new TreeMap<String, String>();
                days.region(start, components.start());
                while (days.find()) {
                    String date = LocalDate.parse(days.group(1), DATE).toString();
                    records.put(date, days.group(2).trim());
                }
                if (records.isEmpty()) throw new IllegalArgumentException("Missing service history");
                result.put(service, records);
            }
            service = components.group(1);
            if (result.size() == 2) break;
            start = components.end();
        }
        if (
            !result.keySet().equals(Set.of("Payment Gateway", "Payouts"))
        ) throw new IllegalArgumentException("Unexpected status page");
        return result;
    }

    @GetMapping("/api/cashfree-status")
    synchronized History history() {
        Instant now = Instant.now();
        if (!now.isBefore(nextAttempt)) {
            nextAttempt = now.plusSeconds(60);
            try {
                var request = HttpRequest.newBuilder(SOURCE)
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
                var response = client.send(
                    request,
                    HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8)
                );
                if (response.statusCode() != 200) throw new IOException("Provider unavailable");
                cached = new History(now, parse(response.body()), false);
                nextAttempt = now.plusSeconds(900);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            } catch (IOException | IllegalArgumentException | DateTimeException unavailable) {
                if (cached != null) cached = new History(cached.fetchedAt, cached.services, true);
            }
        }
        if (cached == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        return cached;
    }
}
