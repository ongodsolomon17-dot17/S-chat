package com.stech.schat.service;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.util.Arrays;
import java.util.Base64;

/**
 * Web Push with the JDK only: RFC 8291 payload encryption (aes128gcm) and RFC 8292 VAPID signing (ES256).
 * No third-party crypto library, so nothing extra to build or keep patched.
 */
final class WebPushCrypto {
    static final int MAX_PAYLOAD = 3900; // single 4096-byte record minus header (86) and tag/delimiter, with margin
    private static final ECParameterSpec P256 = p256();

    private WebPushCrypto() {}

    private static ECParameterSpec p256() {
        try {
            AlgorithmParameters ap = AlgorithmParameters.getInstance("EC");
            ap.init(new ECGenParameterSpec("secp256r1"));
            return ap.getParameterSpec(ECParameterSpec.class);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static String b64e(byte[] b) { return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
    static byte[] b64d(String s) { return Base64.getUrlDecoder().decode(s.trim()); }

    // ---------------------------------------------------------------- keys
    static KeyPair newKeyPair() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            return g.generateKeyPair();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** 65-byte uncompressed point: 0x04 || X || Y */
    static byte[] publicBytes(PublicKey k) {
        ECPoint w = ((ECPublicKey) k).getW();
        byte[] out = new byte[65];
        out[0] = 4;
        System.arraycopy(fixed32(w.getAffineX()), 0, out, 1, 32);
        System.arraycopy(fixed32(w.getAffineY()), 0, out, 33, 32);
        return out;
    }

    static byte[] privateBytes(PrivateKey k) { return fixed32(((ECPrivateKey) k).getS()); }

    static ECPublicKey publicFromBytes(byte[] b) {
        if (b == null || b.length != 65 || b[0] != 4) throw new IllegalArgumentException("Invalid public key");
        try {
            ECPoint p = new ECPoint(new BigInteger(1, Arrays.copyOfRange(b, 1, 33)), new BigInteger(1, Arrays.copyOfRange(b, 33, 65)));
            return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(p, P256));
        } catch (GeneralSecurityException e) { throw new IllegalArgumentException("Invalid public key", e); }
    }

    static ECPrivateKey privateFromBytes(byte[] d) {
        if (d == null || d.length != 32) throw new IllegalArgumentException("Invalid private key");
        try { return (ECPrivateKey) KeyFactory.getInstance("EC").generatePrivate(new ECPrivateKeySpec(new BigInteger(1, d), P256)); }
        catch (GeneralSecurityException e) { throw new IllegalArgumentException("Invalid private key", e); }
    }

    private static byte[] fixed32(BigInteger v) {
        byte[] raw = v.toByteArray(), out = new byte[32];
        if (raw.length > 32) System.arraycopy(raw, raw.length - 32, out, 0, 32); // drop the sign byte
        else System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
        return out;
    }

    // ---------------------------------------------------------------- RFC 8291 encryption
    static byte[] encrypt(byte[] payload, byte[] uaPublic, byte[] authSecret, KeyPair as, byte[] salt) throws GeneralSecurityException {
        if (payload.length > MAX_PAYLOAD) throw new IllegalArgumentException("Payload too large");
        byte[] asPublic = publicBytes(as.getPublic());
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(as.getPrivate());
        ka.doPhase(publicFromBytes(uaPublic), true);
        byte[] ecdh = ka.generateSecret();

        byte[] prkKey = hmac(authSecret, ecdh);
        byte[] keyInfo = concat("WebPush: info\0".getBytes(StandardCharsets.US_ASCII), uaPublic, asPublic);
        byte[] ikm = expand(prkKey, keyInfo, 32);
        byte[] prk = hmac(salt, ikm);
        byte[] cek = expand(prk, "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), 16);
        byte[] nonce = expand(prk, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12);

        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] ciphertext = c.doFinal(concat(payload, new byte[]{2})); // 0x02 = last record

        byte[] header = concat(salt, new byte[]{0, 0, 0x10, 0}, new byte[]{(byte) asPublic.length}, asPublic); // rs = 4096
        return concat(header, ciphertext);
    }

    /** Decrypts what {@link #encrypt} produced (used by tests and to prove the format round-trips). */
    static byte[] decrypt(byte[] body, ECPrivateKey uaPrivate, byte[] uaPublic, byte[] authSecret) throws GeneralSecurityException {
        byte[] salt = Arrays.copyOfRange(body, 0, 16);
        int idLen = body[20] & 0xFF;
        byte[] asPublic = Arrays.copyOfRange(body, 21, 21 + idLen);
        byte[] ct = Arrays.copyOfRange(body, 21 + idLen, body.length);
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(uaPrivate);
        ka.doPhase(publicFromBytes(asPublic), true);
        byte[] prkKey = hmac(authSecret, ka.generateSecret());
        byte[] ikm = expand(prkKey, concat("WebPush: info\0".getBytes(StandardCharsets.US_ASCII), uaPublic, asPublic), 32);
        byte[] prk = hmac(salt, ikm);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(expand(prk, "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), 16), "AES"),
                new GCMParameterSpec(128, expand(prk, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12)));
        byte[] padded = c.doFinal(ct);
        int end = padded.length;
        while (end > 0 && padded[end - 1] == 0) end--;   // strip padding zeros, then the delimiter
        return Arrays.copyOf(padded, end - 1);
    }

    // ---------------------------------------------------------------- RFC 8292 VAPID
    static String vapidJwt(String audience, long expiresAtEpoch, String subject, ECPrivateKey key) throws GeneralSecurityException {
        if (!audience.matches("https://[A-Za-z0-9.\\-:]+") || !subject.matches("[A-Za-z0-9@:/._+\\-]+")) throw new IllegalArgumentException("Bad VAPID claim");
        String h = b64e("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8));
        String c = b64e(("{\"aud\":\"" + audience + "\",\"exp\":" + expiresAtEpoch + ",\"sub\":\"" + subject + "\"}").getBytes(StandardCharsets.UTF_8));
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(key);
        s.update((h + "." + c).getBytes(StandardCharsets.US_ASCII));
        return h + "." + c + "." + b64e(derToRaw(s.sign()));
    }

    /** JWS wants raw R||S (64 bytes); the JDK returns an ASN.1 DER SEQUENCE. */
    static byte[] derToRaw(byte[] der) {
        int i = 2;
        if ((der[1] & 0x80) != 0) i = 2 + (der[1] & 0x7F);
        byte[] out = new byte[64];
        for (int part = 0; part < 2; part++) {
            int len = der[i + 1] & 0xFF;
            byte[] v = Arrays.copyOfRange(der, i + 2, i + 2 + len);
            byte[] f = fixed32(new BigInteger(1, v));
            System.arraycopy(f, 0, out, part * 32, 32);
            i += 2 + len;
        }
        return out;
    }

    // ---------------------------------------------------------------- helpers
    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key.length == 0 ? new byte[32] : key, "HmacSHA256"));
            return m.doFinal(data);
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    /** HKDF-Expand for outputs of at most 32 bytes (a single block), which is all Web Push needs. */
    private static byte[] expand(byte[] prk, byte[] info, int len) {
        return Arrays.copyOf(hmac(prk, concat(info, new byte[]{1})), len);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }
}
