"""Independent check of the Java Web Push code: decrypts the body with the http_ece library (the one pywebpush uses)
and verifies the VAPID signature with `cryptography`. Run WebPushWebhookGuardTest first (it writes xcheck.json).
    pip install http_ece cryptography && python3 webpush_crosscheck.py
"""
import json, base64, http_ece
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric.utils import encode_dss_signature
d = json.load(open("xcheck.json")); b64 = lambda s: base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))
priv = ec.derive_private_key(int.from_bytes(b64(d["ua_private"]), "big"), ec.SECP256R1())
plain = http_ece.decrypt(b64(d["body"]), private_key=priv, auth_secret=b64(d["auth"]), version="aes128gcm").decode()
assert plain == d["plaintext"], "push decrypt mismatch"; print("push body decrypts correctly")
h, c, s = d["jwt"].split("."); sig = b64(s)
pub = ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), b64(d["vapid_public"]))
pub.verify(encode_dss_signature(int.from_bytes(sig[:32], "big"), int.from_bytes(sig[32:], "big")), (h + "." + c).encode(), ec.ECDSA(hashes.SHA256()))
print("VAPID signature verifies")
