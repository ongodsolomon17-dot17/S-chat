# Standalone checks (plain JDK, no Maven needed)
These exercise the pure-logic classes added in the patch. Each file declares the package of the class it tests.
To run one (example): copy the class under test and the test into a folder matching their package, then
`javac -d out <both files> && java -cp out <package>.<TestClass>`
- UploadInspectorTest  -> service/UploadInspector.java   (15 checks, incl. forged files and an image bomb)
- SessionPolicyTest    -> service/SessionPolicy.java     (10 checks: rotation, two-tab grace, reuse = theft, expiry)
- TotpAndSecretBoxTest -> service/TotpUtil.java + SecretBox.java (21 checks, incl. RFC 6238 vectors)
- TokenGateTest        -> security/TokenGate.java        (12 checks: suspended, demoted, revoked, same-second sign-in)
- WebPushWebhookGuardTest -> service/WebPushCrypto.java + UrlGuard.java + WebhookSigner.java (33 checks: the official RFC 8291 example byte-for-byte,
  round-trips, tamper detection, SSRF guard, webhook signatures). Pass `-DexpectSig=<hex>` where hex = HMAC-SHA256("whsec_test", `1700000000.{"a":1}`).
  `webpush_crosscheck.py` then proves an independent library can decrypt our push bodies and verify our VAPID signature.
