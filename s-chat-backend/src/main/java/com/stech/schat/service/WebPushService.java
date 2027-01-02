package com.stech.schat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stech.schat.model.PushSubscription;
import com.stech.schat.model.User;
import com.stech.schat.repository.PushSubscriptionRepository;
import com.stech.schat.repository.UserRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

/**
 * Closed-app notifications. Entirely optional: with no VAPID keys configured this service is inert and nothing else changes
 * (the super-admin Setup tab shows it as "not configured"). Notifications carry no message text unless PUSH_SHOW_PREVIEW=true.
 */
@Service
public class WebPushService {

    public record Keys(String publicKey, String privateKey) {}

    private static final Logger log = LoggerFactory.getLogger(WebPushService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_SUBSCRIPTIONS_PER_USER = 10;

    private final PushSubscriptionRepository subs;
    private final UserRepository users;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ThreadPoolExecutor exec = new ThreadPoolExecutor(2, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(500), new ThreadPoolExecutor.DiscardPolicy());
    private final Map<UUID, Long> lastPush = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final ECPrivateKey vapidPrivate;
    private final String vapidPublic;
    private final String subject;
    private final boolean preview;

    public WebPushService(PushSubscriptionRepository subs, UserRepository users,
                          @Value("${app.push.vapid-public:}") String pub, @Value("${app.push.vapid-private:}") String priv,
                          @Value("${app.push.subject:}") String configuredSubject,
                          @Value("${app.push.show-preview:false}") boolean preview,
                          @Value("${app.cors.allowed-origins:}") String corsOrigins) {
        this.subs = subs;
        this.users = users;
        this.preview = preview;
        ECPrivateKey key = null;
        String publicOk = null;
        if (!pub.isBlank() && !priv.isBlank()) {
            try {
                WebPushCrypto.publicFromBytes(WebPushCrypto.b64d(pub));
                key = WebPushCrypto.privateFromBytes(WebPushCrypto.b64d(priv));
                publicOk = pub.trim();
            } catch (RuntimeException e) {
                log.warn("PUSH_VAPID_PUBLIC / PUSH_VAPID_PRIVATE are set but invalid, so Web Push stays off: {}", e.getMessage());
            }
        }
        this.vapidPrivate = key;
        this.vapidPublic = publicOk;
        // VAPID needs a contact. Use the configured one, else the first https frontend origin, else a placeholder.
        String s = configuredSubject == null ? "" : configuredSubject.trim();
        if (s.isEmpty()) {
            for (String o : corsOrigins.split(",")) if (o.trim().startsWith("https://")) { s = o.trim(); break; }
        }
        this.subject = s.isEmpty() ? "mailto:admin@example.com" : s;
        log.info("Web Push is {}", isConfigured() ? "ON" : "OFF (set PUSH_VAPID_PUBLIC / PUSH_VAPID_PRIVATE to enable)");
    }

    public boolean isConfigured() { return vapidPrivate != null; }
    public String publicKey() { return vapidPublic; }

    /** For the super-admin Setup tab: a fresh key pair to paste into the environment. Nothing is stored. */
    public static Keys generateKeys() {
        KeyPair kp = WebPushCrypto.newKeyPair();
        return new Keys(WebPushCrypto.b64e(WebPushCrypto.publicBytes(kp.getPublic())), WebPushCrypto.b64e(WebPushCrypto.privateBytes(kp.getPrivate())));
    }

    @Transactional
    public void subscribe(UUID userId, String endpoint, String p256dh, String auth, String userAgent) {
        if (!isConfigured()) throw new IllegalArgumentException("Notifications aren't available right now");
        if (endpoint == null || !UrlGuard.isPublicHttps(endpoint, UrlGuard.DNS)) throw new IllegalArgumentException("Invalid notification endpoint");
        try {
            WebPushCrypto.publicFromBytes(WebPushCrypto.b64d(p256dh));
            if (WebPushCrypto.b64d(auth).length != 16) throw new IllegalArgumentException();
        } catch (RuntimeException e) { throw new IllegalArgumentException("Invalid notification keys"); }
        PushSubscription s = subs.findByEndpoint(endpoint).orElse(null);
        if (s == null) {
            List<PushSubscription> mine = subs.findByUserIdOrderByCreatedAtAsc(userId);
            for (int i = 0; i <= mine.size() - MAX_SUBSCRIPTIONS_PER_USER; i++) subs.delete(mine.get(i)); // keep the newest
            s = PushSubscription.builder().endpoint(endpoint).build();
        }
        s.setUserId(userId); // a browser profile that switches account moves the subscription with it
        s.setP256dh(p256dh.trim());
        s.setAuth(auth.trim());
        s.setUserAgent(userAgent == null ? null : userAgent.substring(0, Math.min(200, userAgent.length())));
        subs.save(s);
    }

    @Transactional
    public void unsubscribe(UUID userId, String endpoint) { if (endpoint != null) subs.deleteByUserIdAndEndpoint(userId, endpoint); }

    /** Fire-and-forget; never throws and never slows the chat path. */
    public void notifyNewMessage(UUID recipientId, UUID senderId, String text) {
        if (!isConfigured()) return;
        long now = System.currentTimeMillis();
        Long last = lastPush.put(recipientId, now);
        if (last != null && now - last < 2000) return; // flood control; the notification tag collapses bursts anyway
        if (lastPush.size() > 50_000) lastPush.clear();
        exec.execute(() -> {
            try {
                List<PushSubscription> list = subs.findByUserId(recipientId);
                if (list.isEmpty()) return;
                String name = users.findById(senderId).map(User::getUsername).orElse("Someone");
                String body = preview && text != null && !text.isBlank() ? (text.length() > 80 ? text.substring(0, 80) + "…" : text) : "New message";
                byte[] payload = JSON.writeValueAsBytes(Map.of("title", name, "body", body, "tag", "chat-" + senderId,
                        "url", "/app/c/" + URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20")));
                for (PushSubscription s : list) sendOne(s, payload);
            } catch (Exception e) {
                log.debug("Push notification failed: {}", e.toString());
            }
        });
    }

    /** Closed-app notification for a group message. The title is the group name; a mention says so. */
    public void notifyGroupMessage(UUID recipientId, UUID groupId, String groupName, String senderName, String text, boolean mentioned) {
        if (!isConfigured()) return;
        long now = System.currentTimeMillis();
        Long last = lastPush.put(recipientId, now);
        if (last != null && now - last < 2000) return;
        exec.execute(() -> {
            try {
                List<PushSubscription> list = subs.findByUserId(recipientId);
                if (list.isEmpty()) return;
                String body = mentioned ? senderName + " mentioned you"
                        : preview && text != null && !text.isBlank() ? senderName + ": " + (text.length() > 80 ? text.substring(0, 80) + "…" : text)
                        : senderName + " sent a message";
                byte[] payload = JSON.writeValueAsBytes(Map.of("title", groupName, "body", body, "tag", "group-" + groupId, "url", "/app/g/" + groupId));
                for (PushSubscription s : list) sendOne(s, payload);
            } catch (Exception e) {
                log.debug("Group push notification failed: {}", e.toString());
            }
        });
    }

    private void sendOne(PushSubscription s, byte[] payload) {
        try {
            if (!UrlGuard.isPublicHttps(s.getEndpoint(), UrlGuard.DNS)) return; // re-checked at send time (DNS can change)
            URI u = URI.create(s.getEndpoint());
            byte[] salt = new byte[16];
            random.nextBytes(salt);
            byte[] body = WebPushCrypto.encrypt(payload, WebPushCrypto.b64d(s.getP256dh()), WebPushCrypto.b64d(s.getAuth()), WebPushCrypto.newKeyPair(), salt);
            String jwt = WebPushCrypto.vapidJwt(u.getScheme() + "://" + u.getAuthority(), Instant.now().plusSeconds(12 * 3600).getEpochSecond(), subject, vapidPrivate);
            HttpRequest req = HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(10))
                    .header("Content-Encoding", "aes128gcm").header("Content-Type", "application/octet-stream")
                    .header("TTL", "86400").header("Urgency", "normal")
                    .header("Authorization", "vapid t=" + jwt + ", k=" + vapidPublic)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            int code = http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (code == 404 || code == 410) subs.deleteByEndpoint(s.getEndpoint()); // the browser unsubscribed
            else if (code >= 400) log.debug("Push service answered {}", code);
        } catch (Exception e) {
            log.debug("Push delivery failed: {}", e.toString());
        }
    }

    @PreDestroy
    void shutdown() { exec.shutdownNow(); }
}
