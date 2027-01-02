# How to open the super-admin and developer interfaces

## Super-admin interface (inside the S-Chat app)
1. Make your account a super admin (one time; nothing in the app can do this on purpose). In your database's SQL editor:
   `UPDATE app_users SET role = 'SUPERADMIN' WHERE username = 'your_username';`
   It applies within ~20 seconds; reload the app or sign out and in.
2. Sign in, then click **Admin** (shield icon) in the navigation, or open `https://<your-app-domain>/app/admin`.
3. Tabs (super admins only): **Reports** (moderation) · **Setup** (what isn't configured yet) · **Developers** (raise limits, suspend/restore) · **Platform settings** (switches for developer email verification and the authenticator app).
4. `UPDATE app_users SET role = 'ADMIN' ...` gives a moderator who only sees Reports.

## Developer API interface
- Portal: `https://<your-app-domain>/developers/` (served by your frontend; reads the API address from `js/config.js`).
  A standalone single-file copy, `s-chat-developers.html`, can be hosted anywhere (then set `OTP_UI_ORIGINS` on the backend to that address).
- Create an account -> (verify email if that switch is on) -> **Create key** (shown once; tick *Test key* for the sandbox) -> add webhooks if you want them.
- API (call from the developer's SERVER only): `POST https://<backend>/api/v1/otp/send` and `/verify` with `Authorization: Bearer schat_sk_...`.
- Manage developers from Admin -> **Developers**.
