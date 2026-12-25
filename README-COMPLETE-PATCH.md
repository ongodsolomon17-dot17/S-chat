# S-Chat complete patch (H1, H2, H3 + OTP provider / developer platform)

Copy the contents of this `S-chat/` folder over your repository root (paths match your project).
33 project files: 13 modified, 20 new. Nothing in your existing frontend source was edited.
**Not compiled with Maven in my environment.** Run `mvn -q -DskipTests package` and test before deploying.

## What is in it
| Item | Files |
|---|---|
| H1 delete-for-everyone also deletes the uploaded file | ChatService |
| H2 real file-type check + image-bomb guard | UploadInspector (new), SupabaseStorageService |
| H3 configurable refresh cookie (SameSite/Domain) | AuthController, application.yml, render.yaml, .env.example, vercel.same-origin-proxy.json, docs/H3-SAME-SITE-COOKIES.md |
| JWT secret length checked in bytes | JwtService |
| Email/SMS OTP API (`/api/otp/*`, optional) | OtpService, OtpController, OtpRequest, OtpRequestRepository, V11 migration, RecoverySender, TwilioSmsSender, ResendEmailSender, optional-s-chat-otp-sms-email.html |
| Developer platform: S-Chat as OTP provider (`/api/dev/*`, `/api/v1/otp/*`) | Developer, OtpApiKey, DmOtpRequest + 3 repositories, DeveloperService, DmOtpService, SystemSender, DeveloperController, DmOtpController, V12 migration, JwtAuthFilter, SecurityConfig, AuthService, ChatService, s-chat-developers.html |

## Environment (Render)
- `OTP_UI_ORIGINS` = origin where you host `s-chat-developers.html` (CORS), e.g. https://developers.yourdomain.com
- `DEV_HMAC_SECRET`, `OTP_HMAC_SECRET` (render.yaml generates them), optional `DEV_DEFAULT_DAILY_LIMIT`
- `OTP_API_KEYS`, `OTP_ALLOWED_PREFIXES` only if you use the optional SMS/email API
- `AUTH_COOKIE_SAMESITE` (None now; set Lax after moving app+API under one domain), `AUTH_COOKIE_DOMAIN` (optional)

## Frontend
- Host `s-chat-developers.html` anywhere; edit `DEV_CONFIG.apiBase` at the top.
- For H3 follow `docs/H3-SAME-SITE-COOKIES.md`.

## Developer API (server-to-server, `Authorization: Bearer schat_sk_...`)
POST /api/v1/otp/send   {"user":"alice","purpose":"login"} -> {"requestId","expiresInSeconds"}
POST /api/v1/otp/verify {"requestId","code"}               -> {"valid":true,"sub","username","purpose"} | {"valid":false,"reason",...}

## Test checklist
1. Backend boots; Flyway applies V11 and V12; log shows "S-Chat Verify sender ready".
2. Dev portal: create account -> create key -> send code to your own S-Chat username -> DM appears -> verify OK -> message becomes "no longer valid".
3. Revoke key -> send returns 401. A normal user token gets 403 on /api/dev/keys.
4. Upload a renamed .exe as .pdf -> rejected. Delete a message with an attachment -> file gone from storage.
5. iPhone/Safari: sign in, reload, stay signed in (after the H3 change).

## Not built yet
H4 (per-device sessions + refresh rotation), developer email verification / password reset, user-side "connected apps" controls.
