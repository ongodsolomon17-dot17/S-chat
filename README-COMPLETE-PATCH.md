# S-Chat complete patch — H1–H4, M1, M4, OTP provider & developer platform, super-admin Setup tab, authenticator app, Web Push, webhooks, group chat

Copy the contents of this `S-chat/` folder over your repository root (paths match). 101 project files (see list in the zip).
**Not compiled with Maven in my environment.** Run `mvn -q -DskipTests package` and test before deploying.
What I did verify: every Java/JS file passes a syntax check; the TOTP vectors, upload checks, refresh-rotation rules and token-gate rules
ran as standalone programs (all passed; sources in `docs/standalone-tests/`), and the QR output was decoded back with an independent reader.

## What is in it
| Item | Summary |
|---|---|
| H1 | Delete-for-everyone also deletes the uploaded file |
| H2 | Real file-type check (magic bytes) + image-bomb guard on uploads |
| H3 | Refresh cookie `SameSite`/`Domain` configurable (`docs/H3-SAME-SITE-COOKIES.md`) |
| **H4** | **Per-device sessions** (`user_sessions`), refresh-token **rotation + reuse detection**, instant revocation (suspend / password change / sign-out), "Devices" card in Settings |
| **Group chat (new screens + parity)** | Your app had group chat on the server but **no group screens at all**. Now: groups appear in the Chats list (with unread badges and typing), **New group** button, a full group conversation (sender names, **replies, reactions, edit, delete** — admins can delete anyone's, **@mentions** with a picker, **read-by / message info**, typing indicator, attachments, duplicate-proof sends, offline retry), and a **Group info** dialog (rename, photo, add/remove members, make admin, transfer ownership, leave). Offline members get a Web Push alert ("X mentioned you") when push is configured |
| **Developer portal inside your app** | `https://<your-app>/developers/` (no separate hosting; reads the API address from `js/config.js`) |
| **Access guide** | `docs/ACCESS-GUIDE.md`: how to open the super-admin and developer interfaces |
| **Setup tab (super admin)** | New **Setup** tab lists everything not configured yet (email, Web Push keys, portal address, secrets, cookie, TURN, DB schema mode…) with how to fix each, a red/amber count badge on the tab and a banner on the Admin page. **Nothing is required to boot: every optional feature stays off, never errors, until its settings exist.** |
| **Web Push (closed-app notifications)** | Pure-JDK RFC 8291 + VAPID (no new libraries). Users turn it on in Settings → Notifications. Off until `PUSH_VAPID_*` are set; the Setup tab has a **Generate keys** button. Alerts show *who* wrote, not what (unless `PUSH_SHOW_PREVIEW=true`) |
| **Webhooks** | Developers add up to 3 HTTPS endpoints in the portal; signed `otp.sent / otp.verified / otp.failed` events, retries, auto-disable after repeated failures, SSRF-guarded. Zero effect if unused |
| **Sandbox (test) keys** | `schat_sk_test_…` keys never message real people; code is always `123456`; `sandbox_not_found/blocked/rate_limited` usernames test every error path. Allowed before email verification |
| **Suspension / restore emails** | Developers are emailed when suspended or restored (silently skipped if email isn't configured; the Setup tab says so) |
| **M4 idempotent sends** | A retried chat message (after a lost ack) is acknowledged, never duplicated (unique index per sender + client id) |
| **Reply box hidden for `schat.verify`** | Automated sender: no composer, no call buttons |
| **CI** | `.github/workflows/ci.yml`: Maven build, JS syntax check, CodeQL, dependency review. **This is the first real compile of the Java; fix anything it reports** |
| **M1** | Access tokens are now checked against the account's *current* state (20 s cache): suspended, deleted, role-changed or password-reset accounts lose access within seconds — on every instance, and **even right after a backend restart** (state is in the DB; revoked sessions are reloaded at startup) |
| **Developer admin tools** | Super-admin **Developers** tab: search developers, see usage, **raise a key's daily limit**, **suspend / restore** (keys stop instantly, portal session is cut off, reason shown at sign-in) — all audited |
| **QR code for the authenticator app** | Setup now shows a scannable QR (MIT `qrcode-generator`, bundled in `js/vendor/`, CSP unchanged); manual key stays as fallback. Verified: the QR decodes back to the exact `otpauth://` URI |
| Brand | Your S-Chat icon is the logo + favicon of the developer portal and the OTP page |
| Developer platform | S-Chat as OTP provider: portal page, API keys, codes delivered as DMs from `schat.verify` |
| **Super-admin switches** | New **Platform settings** tab (super admins only). All features are **OFF until switched on**; changes are audited |
| **Developer email verification & password reset** | Works only when the super admin turns it on (and Resend is configured) |
| **Authenticator app (TOTP 2FA)** | Users enable it in Settings; sign-in asks for the code; 10 one-time backup codes; works only when switched on |
| **Connected apps** | Users see which apps asked to verify them, can block an app/developer, or opt out entirely |
| Optional | `/api/otp/*` SMS/email OTP API + `optional-s-chat-otp-sms-email.html` |

## Deploy steps
1. Copy files, build, deploy. Flyway applies **V11 → V18** automatically.
2. New environment variables (render.yaml generates the secrets): `DEV_HMAC_SECRET`, `OTP_HMAC_SECRET`, `AUTH_TOTP_KEY`
   (encrypts authenticator seeds — **keep it stable; changing it locks enrolled users out**), `OTP_UI_ORIGINS` (where you host the portal),
   `AUTH_COOKIE_SAMESITE` / `AUTH_COOKIE_DOMAIN` (H3), optional `JWT_SESSION_MAX_DAYS` (default 90), `DEV_DEFAULT_DAILY_LIMIT`.
3. Host `s-chat-developers.html` and set `DEV_CONFIG.apiBase` at the top of the file.
4. Sign in as a **SUPERADMIN** → Admin → **Platform settings** and switch on what you want:
   - *Developer email verification & password reset* (needs `RESEND_API_KEY` + a verified sender)
   - *Authenticator app (2-step verification)*
   Then open the **Setup** tab to see what's still unconfigured (Web Push keys, email, portal address…).

## How the switches behave
- OFF is the default for both. While OFF: no verification emails are sent, developers aren't blocked from creating keys, the verify/reset
  endpoints answer "not enabled", the Authenticator card is hidden, and **sign-in does not ask for an authenticator code** (even for users who enrolled earlier).
- Turning the authenticator feature back ON re-enables enforcement for everyone who enrolled.
- If the email feature is ON but Resend isn't configured, nothing is enforced (the log warns), so developers can't get locked out.
- Because email verification is OFF by default, **password reset by email is also off** until you enable it.

## New environment variables (all optional)
`PUSH_VAPID_PUBLIC`, `PUSH_VAPID_PRIVATE` (generate in the Setup tab), `PUSH_SUBJECT`, `PUSH_SHOW_PREVIEW`. `DEV_HMAC_SECRET` also protects webhook secrets: don't change it casually.

## New API surface
- Users: `GET /api/sessions`, `DELETE /api/sessions/{id}`, `POST /api/sessions/revoke-others`
- Users: `GET /api/2fa/status`, `POST /api/2fa/setup|confirm|disable`; sign-in step 2: `POST /api/auth/2fa/verify`
- Users: `GET /api/connected-apps`, `PUT /api/connected-apps/settings`, `POST|DELETE /api/connected-apps/{developerId}/block`
- Super admin: `GET /api/superadmin/settings`, `PUT /api/superadmin/settings/{key}`
- Super admin: `GET /api/superadmin/developers?q=&page=`, `GET /api/superadmin/developers/{id}`, `PUT /api/superadmin/developers/keys/{keyId}/limit`, `POST /api/superadmin/developers/{id}/suspend|restore`
- Public: `GET /api/public/features`
- Users: `GET /api/push/config`, `POST /api/push/subscribe|unsubscribe`
- Super admin: `GET /api/superadmin/setup`, `POST /api/superadmin/setup/vapid-keys`
- Developers: `GET|POST /api/dev/webhooks`, `DELETE /api/dev/webhooks/{id}`, `POST /api/dev/webhooks/{id}/test`; keys accept `{"sandbox":true}`
- Developers: `/api/dev/auth/{signup,login,verify-email,resend-verification,forgot-password,reset-password}`, `/api/dev/keys`
- Developer API (server-to-server): `POST /api/v1/otp/send|verify`

## Please test (group chat)
1. Chats → **New group** → name it, pick 2 friends → Create.
2. Send a message, reply to one, react (double-tap = ❤️), edit one, delete one (admins can delete anyone's), mention `@friend` (pick from the list).
3. From a friend's account: the group shows an unread badge; opening it clears it; your ticks turn blue when everyone has read (long-press → **Message info**).
4. Group info: rename, make someone admin, remove a member, leave (the creator must transfer ownership first).

## Please test (previous round)
1. Fresh deploy with NO new variables: the app boots and works; Admin → **Setup** shows the unset items.
2. Setup → Push → **Generate keys** → paste into Render → redeploy → Settings → **Notifications** → turn on → close the app → have a friend message you → alert arrives; tapping opens that chat.
3. Developer portal: create a **test key**, `send` to `anyname`, `verify` with `123456`; try `sandbox_not_found`. Add a webhook (e.g. https://webhook.site URL), press **Send test**, then run a send/verify and watch the events arrive; check the `X-SChat-Signature` with the snippet in the portal.
4. Suspend a developer → they get an email (if Resend is set) → restore → another email.
5. Kill your connection right after sending a chat message, reconnect: no duplicate message.
6. Open the chat with `schat.verify`: no reply box or call buttons.
7. Push the repo to GitHub: the **CI** workflow runs and compiles everything.

## Please test (previous round)
- Super admin → Admin → **Developers**: raise a key's limit, then send codes past the old limit; suspend the developer → their key returns 401 and the portal signs them out; restore → works again.
- Settings → Authenticator app → the QR scans in Google Authenticator/Authy.
- Change a user's role in the DB (or suspend them) → their open app is refused within ~20 s, then recovers via refresh when the role merely changed.
- Restart the backend right after signing a device out → that device's old access token is still refused.

## Please test (earlier)
1. Sign in on two browsers; Settings → Devices shows both; sign one out; its next request is refused within seconds.
2. Copy a refresh cookie, use it twice from curl: the second use revokes that session (log: "Refresh-token reuse detected").
3. Super admin turns the authenticator feature on → enable it as a user with Google Authenticator → sign out/in → code requested; try a backup code; turn feature off → sign-in no longer asks.
4. Developer portal: with the email switch ON, sign up → code arrives → verify → create key. With it OFF none of that appears.
5. Send a code to yourself via the API → block that app in Settings → Connected apps → the next send returns `user_unavailable`.
6. Safari/iPhone: sign in, reload, stay signed in (after the H3 domain change).

## Known limits / next
- Session-level revocation is instant on the instance that handled it and within ~20 s on others (and reloaded after restarts). Redis would make it instant everywhere.
- Revoking another device's session doesn't force-close its open WebSocket; it just can't reconnect.
- Not built yet (bigger projects): **Redis** for running more than one backend instance (shared rate limits + cross-instance WebSocket delivery), end-to-end encryption, multi-device key management, TURN hosting. Group chat has no mute/pin/search/invite-links yet.
