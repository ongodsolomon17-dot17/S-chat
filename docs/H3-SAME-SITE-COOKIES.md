# H3 — Fix the cross-site refresh cookie (Safari / iPhone sign-outs)

**Problem:** the app (`*.vercel.app`) and API (`*.onrender.com`) are different sites. The refresh cookie is therefore
third-party (`SameSite=None`), which Safari and several privacy browsers block. Result: after a reload, those users are
signed out because the browser never sends the refresh cookie.

**Fix:** make the cookie first-party. The backend now reads `AUTH_COOKIE_SAMESITE` and `AUTH_COOKIE_DOMAIN`
(defaults unchanged: `None`), so you can switch with no further code changes.

## Option A (recommended): one domain, two subdomains
1. Buy a domain. Point `app.yourdomain.com` at Vercel and `api.yourdomain.com` at Render (add as custom domains; both issue TLS automatically).
2. Render env: `AUTH_COOKIE_SAMESITE=Lax`, `CORS_ALLOWED_ORIGINS=https://app.yourdomain.com` (keep the old origin during the move), leave `AUTH_COOKIE_DOMAIN` blank.
3. Frontend `js/config.js`: `API_BASE_URL: "https://api.yourdomain.com/api"`, `WS_URL: "wss://api.yourdomain.com/ws"`.
4. `vercel.json` CSP: replace `https://*.onrender.com wss://*.onrender.com` in `connect-src` with `https://api.yourdomain.com wss://api.yourdomain.com` (this also removes the "any Render app" wildcard).
5. Deploy backend first, then frontend. Users sign in once more (old cookies are scoped to the old host).
No proxy limits, no cold-start timeouts, and `Lax` also hardens CSRF.

## Option B (free, interim): proxy the API through Vercel
Use `vercel.same-origin-proxy.json` as your `vercel.json` and set `API_BASE_URL: "/api"` in `js/config.js`; keep `WS_URL` pointing at Render
(WebSockets use a one-time ticket, not the cookie, so they are unaffected). Set `AUTH_COOKIE_SAMESITE=Lax` and `TRUSTED_PROXY_HOPS=2`.
**Caveats — verify before relying on it:**
- **Rate limiting:** a second proxy hop means `TRUSTED_PROXY_HOPS` must be 2. Log in from two networks and confirm the two get separate rate-limit buckets;
  if they share one, users will lock each other out.
- **Render free-tier cold starts** (~30-60 s) can exceed Vercel's proxy timeout, so the first request after idle may fail.
- **Large uploads** (up to 50 MB) may hit Vercel's request-size limits; test a big video upload.
Because of these, treat Option B as a stop-gap.

## How to verify
1. DevTools → Application → Cookies: `schat_refresh` shows `SameSite=Lax` (or `None` before the change), `Secure`, `HttpOnly`.
2. Sign in on an **iPhone/Safari**, reload the page: you should stay signed in.
3. Server log no longer prints the "SameSite=None (cross-site)" warning at startup.
