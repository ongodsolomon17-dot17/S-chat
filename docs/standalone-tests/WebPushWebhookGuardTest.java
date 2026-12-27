package com.stech.schat.service;
import java.net.*; import java.nio.charset.StandardCharsets; import java.nio.file.*; import java.security.*; import java.security.interfaces.*; import java.util.*;
public class WebPushWebhookGuardTest {
  static int ok=0,bad=0; static void eq(String n,Object a,Object b){ if(Objects.equals(a,b)) ok++; else {bad++; System.out.println("FAIL "+n+": "+a+" != "+b);} }
  static InetAddress ip(String s){ try{return InetAddress.getByName(s);}catch(Exception e){throw new RuntimeException(e);} }
  public static void main(String[] x) throws Exception {
    // ---- RFC 8291 Appendix A vector
    byte[] asPriv=WebPushCrypto.b64d("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw");
    byte[] asPub=WebPushCrypto.b64d("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8");
    byte[] uaPub=WebPushCrypto.b64d("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4");
    byte[] uaPriv=WebPushCrypto.b64d("q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94");
    byte[] auth=WebPushCrypto.b64d("BTBZMqHH6r4Tts7J_aSIgg"), salt=WebPushCrypto.b64d("DGv6ra1nlYgDCS1FRnbzlw");
    KeyPair as=new KeyPair(WebPushCrypto.publicFromBytes(asPub), WebPushCrypto.privateFromBytes(asPriv));
    eq("pub bytes roundtrip", WebPushCrypto.b64e(WebPushCrypto.publicBytes(as.getPublic())), WebPushCrypto.b64e(asPub));
    eq("priv bytes roundtrip", WebPushCrypto.b64e(WebPushCrypto.privateBytes(as.getPrivate())), WebPushCrypto.b64e(asPriv));
    byte[] body=WebPushCrypto.encrypt("When I grow up, I want to be a watermelon".getBytes(StandardCharsets.UTF_8), uaPub, auth, as, salt);
    String expected="DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN";
    eq("RFC 8291 vector (byte-exact)", WebPushCrypto.b64e(body), expected);
    eq("RFC decrypt", new String(WebPushCrypto.decrypt(body, WebPushCrypto.privateFromBytes(uaPriv), uaPub, auth),StandardCharsets.UTF_8), "When I grow up, I want to be a watermelon");
    // ---- fresh keys, random salt, JSON payload, tamper detection, size limit
    KeyPair ua=WebPushCrypto.newKeyPair(); byte[] ua65=WebPushCrypto.publicBytes(ua.getPublic()); byte[] a16=new byte[16], s16=new byte[16]; new SecureRandom().nextBytes(a16); new SecureRandom().nextBytes(s16);
    String json="{\"title\":\"S-Chat\",\"body\":\"New message from ✓ alice\",\"url\":\"/app/c/alice\"}";
    byte[] enc=WebPushCrypto.encrypt(json.getBytes(StandardCharsets.UTF_8), ua65, a16, WebPushCrypto.newKeyPair(), s16);
    eq("roundtrip json", new String(WebPushCrypto.decrypt(enc,(ECPrivateKey)ua.getPrivate(),ua65,a16),StandardCharsets.UTF_8), json);
    byte[] t=enc.clone(); t[t.length-3]^=1; boolean threw=false; try{ WebPushCrypto.decrypt(t,(ECPrivateKey)ua.getPrivate(),ua65,a16);}catch(GeneralSecurityException e){threw=true;} eq("tamper detected", threw, true);
    threw=false; try{ WebPushCrypto.encrypt(new byte[4000], ua65, a16, WebPushCrypto.newKeyPair(), s16);}catch(IllegalArgumentException e){threw=true;} eq("oversize rejected", threw, true);
    threw=false; try{ WebPushCrypto.publicFromBytes(new byte[]{1,2,3});}catch(IllegalArgumentException e){threw=true;} eq("bad public key rejected", threw, true);
    // ---- VAPID
    KeyPair v=WebPushCrypto.newKeyPair(); String jwt=WebPushCrypto.vapidJwt("https://fcm.googleapis.com", 1900000000L, "mailto:admin@example.com", (ECPrivateKey)v.getPrivate());
    eq("jwt has 3 parts", jwt.split("\\.").length, 3); eq("sig is 64 raw bytes", WebPushCrypto.b64d(jwt.split("\\.")[2]).length, 64);
    threw=false; try{ WebPushCrypto.vapidJwt("https://x\"evil", 1L, "mailto:a@b.c", (ECPrivateKey)v.getPrivate()); }catch(IllegalArgumentException e){threw=true;} eq("claim injection rejected", threw, true);
    // ---- SSRF guard (fake resolver: no network needed)
    UrlGuard.Resolver r = h -> switch (h) { case "hooks.example.com" -> new InetAddress[]{ip("93.184.216.34")}; case "mixed.example.com" -> new InetAddress[]{ip("93.184.216.34"), ip("10.0.0.5")};
        case "meta.example.com" -> new InetAddress[]{ip("169.254.169.254")}; case "loop.example.com" -> new InetAddress[]{ip("127.0.0.1")}; case "v6.example.com" -> new InetAddress[]{ip("fd00::1")}; case "cgnat.example.com" -> new InetAddress[]{ip("100.64.1.1")};
        case "v6pub.example.com" -> new InetAddress[]{ip("2606:4700:4700::1111")}; default -> throw new UnknownHostException(h); };
    eq("public https ok", UrlGuard.isPublicHttps("https://hooks.example.com/schat", r), true);
    eq("public https :8443 ok", UrlGuard.isPublicHttps("https://hooks.example.com:8443/x", r), true);
    eq("public ipv6 ok", UrlGuard.isPublicHttps("https://v6pub.example.com/x", r), true);
    eq("http rejected", UrlGuard.isPublicHttps("http://hooks.example.com/x", r), false);
    eq("private mixed rejected", UrlGuard.isPublicHttps("https://mixed.example.com/x", r), false);
    eq("metadata ip rejected", UrlGuard.isPublicHttps("https://meta.example.com/x", r), false);
    eq("loopback rejected", UrlGuard.isPublicHttps("https://loop.example.com/x", r), false);
    eq("ula ipv6 rejected", UrlGuard.isPublicHttps("https://v6.example.com/x", r), false);
    eq("cgnat rejected", UrlGuard.isPublicHttps("https://cgnat.example.com/x", r), false);
    eq("ip literal rejected", UrlGuard.isPublicHttps("https://93.184.216.34/x", r), false);
    eq("localhost rejected", UrlGuard.isPublicHttps("https://localhost/x", r), false);
    eq("credentials rejected", UrlGuard.isPublicHttps("https://user:pw@hooks.example.com/x", r), false);
    eq("odd port rejected", UrlGuard.isPublicHttps("https://hooks.example.com:6379/x", r), false);
    eq("unresolvable rejected", UrlGuard.isPublicHttps("https://nope.example.com/x", r), false);
    eq("garbage rejected", UrlGuard.isPublicHttps("not a url", r), false);
    eq("null rejected", UrlGuard.isPublicHttps(null, r), false);
    // ---- webhook signer
    eq("signer known value", WebhookSigner.sign("whsec_test", 1700000000L, "{\"a\":1}"), System.getProperty("expectSig"));
    String hdr=WebhookSigner.header("whsec_test",1700000000L,"{\"a\":1}");
    eq("verify ok", WebhookSigner.verify("whsec_test",hdr,"{\"a\":1}",1700000100L,300), true);
    eq("verify wrong body", WebhookSigner.verify("whsec_test",hdr,"{\"a\":2}",1700000100L,300), false);
    eq("verify wrong secret", WebhookSigner.verify("whsec_other",hdr,"{\"a\":1}",1700000100L,300), false);
    eq("verify replay (too old)", WebhookSigner.verify("whsec_test",hdr,"{\"a\":1}",1700009999L,300), false);
    eq("verify garbage header", WebhookSigner.verify("whsec_test","nonsense","{\"a\":1}",1700000100L,300), false);
    // ---- export for the independent Python check
    String xc="{\"ua_private\":\""+WebPushCrypto.b64e(WebPushCrypto.privateBytes(ua.getPrivate()))+"\",\"ua_public\":\""+WebPushCrypto.b64e(ua65)+"\",\"auth\":\""+WebPushCrypto.b64e(a16)
      +"\",\"body\":\""+WebPushCrypto.b64e(enc)+"\",\"plaintext\":"+quote(json)+",\"jwt\":\""+jwt+"\",\"vapid_public\":\""+WebPushCrypto.b64e(WebPushCrypto.publicBytes(v.getPublic()))+"\"}";
    Files.writeString(Path.of("xcheck.json"), xc, StandardCharsets.UTF_8);
    System.out.println("passed="+ok+" failed="+bad);
  }
  static String quote(String s){ StringBuilder b=new StringBuilder("\""); for(char c: s.toCharArray()){ if(c=='"'||c=='\\') b.append('\\').append(c); else if(c<32||c>126) b.append(String.format("\\u%04x",(int)c)); else b.append(c);} return b.append('"').toString(); }
}
