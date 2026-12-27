package com.stech.schat.service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Signs webhook bodies so a developer can prove a request really came from S-Chat. */
final class WebhookSigner {
    private WebhookSigner() {}

    /** Header value: {@code t=<unix seconds>,v1=<hex HMAC-SHA256 of "<t>.<body>">}. */
    static String header(String secret, long timestamp, String body) { return "t=" + timestamp + ",v1=" + sign(secret, timestamp, body); }

    static String sign(String secret, long timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** For documentation/tests: what a receiver does. Rejects bodies older than {@code toleranceSeconds} (replay protection). */
    static boolean verify(String secret, String header, String body, long nowSeconds, long toleranceSeconds) {
        try {
            String t = null, v1 = null;
            for (String part : header.split(",")) {
                if (part.startsWith("t=")) t = part.substring(2);
                else if (part.startsWith("v1=")) v1 = part.substring(3);
            }
            if (t == null || v1 == null) return false;
            long ts = Long.parseLong(t);
            if (Math.abs(nowSeconds - ts) > toleranceSeconds) return false;
            return MessageDigest.isEqual(sign(secret, ts, body).getBytes(StandardCharsets.UTF_8), v1.getBytes(StandardCharsets.UTF_8));
        } catch (RuntimeException e) { return false; }
    }
}
