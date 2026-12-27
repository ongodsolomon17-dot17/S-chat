package com.stech.schat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stech.schat.model.DeveloperWebhook;
import com.stech.schat.repository.DeveloperWebhookRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/**
 * Signed event callbacks for developers (otp.sent, otp.verified, otp.failed). A developer with no webhook costs nothing, and a
 * failing endpoint can never affect the OTP flow: delivery is asynchronous, bounded, retried, and auto-disabled after repeated failures.
 */
@Service
public class WebhookService {

    public record View(UUID id, String url, boolean enabled, int failureCount, Integer lastStatus, Instant lastAttemptAt,
                       String disabledReason, Instant createdAt) {}
    public record Created(String secret, View webhook) {}
    public record TestResult(boolean ok, Integer status, String message) {}

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);
    private static final int MAX_PER_DEVELOPER = 3, AUTO_DISABLE_AFTER = 10;
    private static final long[] RETRY_SECONDS = {2, 30, 300};

    private final DeveloperWebhookRepository repo;
    private final ObjectMapper json;
    private final SecretBox box;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ThreadPoolExecutor exec = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(500), new ThreadPoolExecutor.DiscardPolicy());
    private final ScheduledExecutorService retries = Executors.newSingleThreadScheduledExecutor();
    private final SecureRandom random = new SecureRandom();

    public WebhookService(DeveloperWebhookRepository repo, ObjectMapper json,
                          @Value("${app.jwt.secret}") String jwtSecret, @Value("${app.dev.hmac-secret:}") String devSecret) {
        this.repo = repo;
        this.json = json;
        this.box = new SecretBox("webhooks:" + (devSecret == null || devSecret.isBlank() ? jwtSecret : devSecret));
    }

    public Created register(UUID developerId, String url) {
        String u = url == null ? "" : url.trim();
        if (!UrlGuard.isPublicHttps(u, UrlGuard.DNS)) {
            throw new IllegalArgumentException("Webhook URLs must be public https:// addresses (a domain name, standard port).");
        }
        if (repo.countByDeveloperId(developerId) >= MAX_PER_DEVELOPER) throw new IllegalArgumentException("You can have up to " + MAX_PER_DEVELOPER + " webhooks.");
        byte[] raw = new byte[24];
        random.nextBytes(raw);
        String secret = "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        DeveloperWebhook w = repo.save(DeveloperWebhook.builder().developerId(developerId).url(u).secretEnc(box.encrypt(secret)).build());
        return new Created(secret, view(w));
    }

    public List<View> list(UUID developerId) { return repo.findByDeveloperIdOrderByCreatedAtDesc(developerId).stream().map(this::view).toList(); }

    public void delete(UUID developerId, UUID id) {
        repo.findByIdAndDeveloperId(id, developerId).ifPresent(repo::delete);
    }

    /** One synchronous "ping" so the developer sees immediately whether their endpoint works. */
    public TestResult test(UUID developerId, UUID id) {
        DeveloperWebhook w = repo.findByIdAndDeveloperId(id, developerId).orElseThrow(() -> new IllegalArgumentException("Webhook not found"));
        try {
            String body = envelope("ping", Map.of("message", "This is a test event from S-Chat."));
            int status = post(w, "ping", body);
            record(w, status);
            return new TestResult(status >= 200 && status < 300, status, status >= 200 && status < 300 ? "Your endpoint answered " + status : "Your endpoint answered " + status + " (expected 2xx)");
        } catch (Exception e) {
            record(w, 0);
            return new TestResult(false, null, "Couldn't reach your endpoint: " + e.getClass().getSimpleName());
        }
    }

    /** Queue an event for every enabled webhook of this developer. Never throws. */
    public void emit(UUID developerId, String type, Map<String, Object> data) {
        try {
            List<DeveloperWebhook> targets = repo.findByDeveloperIdAndEnabledTrue(developerId);
            if (targets.isEmpty()) return;
            String body = envelope(type, data);
            for (DeveloperWebhook w : targets) exec.execute(() -> deliver(w.getId(), type, body, 0));
        } catch (Exception e) {
            log.debug("Webhook emit failed: {}", e.toString());
        }
    }

    private void deliver(UUID webhookId, String type, String body, int attempt) {
        try {
            DeveloperWebhook w = repo.findById(webhookId).orElse(null);
            if (w == null || !w.isEnabled()) return;
            int status;
            try { status = post(w, type, body); } catch (Exception e) { status = 0; }
            record(w, status);
            if ((status < 200 || status >= 300) && attempt < RETRY_SECONDS.length) {
                retries.schedule(() -> exec.execute(() -> deliver(webhookId, type, body, attempt + 1)), RETRY_SECONDS[attempt], TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            log.debug("Webhook delivery error: {}", e.toString());
        }
    }

    private int post(DeveloperWebhook w, String type, String body) throws Exception {
        if (!UrlGuard.isPublicHttps(w.getUrl(), UrlGuard.DNS)) throw new IllegalStateException("blocked");
        long ts = Instant.now().getEpochSecond();
        HttpRequest req = HttpRequest.newBuilder(URI.create(w.getUrl())).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json").header("User-Agent", "S-Chat-Webhooks/1")
                .header("X-SChat-Event", type).header("X-SChat-Delivery", UUID.randomUUID().toString())
                .header("X-SChat-Signature", WebhookSigner.header(box.decrypt(w.getSecretEnc()), ts, body))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private void record(DeveloperWebhook w, int status) {
        try {
            w.setLastStatus(status == 0 ? null : status);
            w.setLastAttemptAt(Instant.now());
            if (status >= 200 && status < 300) {
                w.setFailureCount(0);
            } else {
                w.setFailureCount(w.getFailureCount() + 1);
                if (w.getFailureCount() >= AUTO_DISABLE_AFTER) {
                    w.setEnabled(false);
                    w.setDisabledReason("Disabled after repeated failed deliveries");
                }
            }
            repo.save(w);
        } catch (RuntimeException e) {
            log.debug("Could not record webhook result: {}", e.toString());
        }
    }

    private String envelope(String type, Map<String, Object> data) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", "evt_" + UUID.randomUUID().toString().replace("-", ""));
        m.put("type", type);
        m.put("createdAt", Instant.now().toString());
        m.put("data", data);
        return json.writeValueAsString(m);
    }

    private View view(DeveloperWebhook w) {
        return new View(w.getId(), w.getUrl(), w.isEnabled(), w.getFailureCount(), w.getLastStatus(), w.getLastAttemptAt(), w.getDisabledReason(), w.getCreatedAt());
    }

    @PreDestroy
    void shutdown() { exec.shutdownNow(); retries.shutdownNow(); }
}
