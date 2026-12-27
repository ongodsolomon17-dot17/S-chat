// Settings cards: Authenticator app, Devices (signed-in sessions) and Connected apps (who may verify you with S-Chat).
import { html, raw, $, $$, esc, mount } from "../core/util.js";
import { api } from "../core/api.js";
import { toast, confirmDialog, openModal, spinnerBlock } from "../core/ui.js";
import qrcode from "../vendor/qrcode.js"; // MIT, Kazuhiko Arase: bundled so the strict CSP (script-src 'self') still holds

const when = (iso) => (iso ? new Date(iso).toLocaleString([], { dateStyle: "medium", timeStyle: "short" }) : "—");
const ROW = 'class="row" style="cursor:default;padding-left:0;padding-right:0"';

// ------------------------------------------------------------ Devices
export async function paintDevices() {
  const box = $("#devices-body"); if (!box) return;
  try {
    const list = await api("/sessions");
    mount(box, html`<p class="small muted">Everywhere you&#39;re signed in. Don&#39;t recognise one? Sign it out, then change your password.</p>
      ${list.map((s) => html`<div ${raw(ROW)}><div class="meta"><div class="name">${s.device}${s.current ? html` <span class="pill">This device</span>` : ""}</div><div class="small muted">${s.ip} · active ${when(s.lastUsedAt)}</div></div>${s.current ? "" : html`<button class="btn sm secondary" data-rev="${s.id}">Sign out</button>`}</div>`)}
      ${list.length > 1 ? html`<button class="btn secondary" id="rev-others" style="margin-top:10px">Sign out all other devices</button>` : ""}`);
    $$("[data-rev]", box).forEach((b) => b.addEventListener("click", async () => {
      b.disabled = true;
      try { await api(`/sessions/${b.dataset.rev}`, { method: "DELETE" }); toast("Device signed out", "success"); paintDevices(); }
      catch (e) { toast(e.message, "error"); b.disabled = false; }
    }));
    $("#rev-others", box)?.addEventListener("click", async () => {
      if (!(await confirmDialog({ title: "Sign out other devices?", message: "Every device except this one will be signed out.", confirmText: "Sign them out" }))) return;
      try { const r = await api("/sessions/revoke-others", { method: "POST" }); toast(`${r.revoked} device(s) signed out`, "success"); paintDevices(); }
      catch (e) { toast(e.message, "error"); }
    });
  } catch (e) { mount(box, html`<p class="small muted">Couldn&#39;t load your devices (${e.message}).</p>`); }
}

// ------------------------------------------------------------ Connected apps
export async function paintApps() {
  const box = $("#apps-body"); if (!box) return;
  try {
    const o = await api("/connected-apps");
    mount(box, html`<p class="small muted">Apps can ask S-Chat to send you a verification code. They only ever get a yes/no and a private ID, never your messages or contacts.</p>
      <label class="check"><input type="checkbox" id="allow-otp" ${o.allowVerification ? raw("checked") : ""}><span>Let apps verify me with S-Chat</span></label>
      ${o.apps.length ? o.apps.map((a) => html`<div ${raw(ROW)}><div class="meta"><div class="name">${a.appName}${a.blocked ? html` <span class="pill">Blocked</span>` : ""}</div><div class="small muted">${a.codesLast90d} code${a.codesLast90d === 1 ? "" : "s"} in 90 days${a.lastSentAt ? " · last " + when(a.lastSentAt) : ""}</div></div><button class="btn sm secondary" data-app="${a.developerId}" data-blocked="${a.blocked ? 1 : 0}">${a.blocked ? "Unblock" : "Block"}</button></div>`) : html`<p class="small muted" style="margin-top:10px">No app has asked to verify you yet.</p>`}`);
    $("#allow-otp", box).addEventListener("change", async (e) => {
      const cb = e.currentTarget; cb.disabled = true;
      try { await api("/connected-apps/settings", { method: "PUT", body: { allowVerification: cb.checked } }); toast(cb.checked ? "Apps can verify you" : "Apps can no longer verify you", "success"); }
      catch (err) { cb.checked = !cb.checked; toast(err.message, "error"); }
      cb.disabled = false;
    });
    $$("[data-app]", box).forEach((b) => b.addEventListener("click", async () => {
      b.disabled = true;
      try { await api(`/connected-apps/${b.dataset.app}/block`, { method: b.dataset.blocked === "1" ? "DELETE" : "POST" }); paintApps(); }
      catch (e) { toast(e.message, "error"); b.disabled = false; }
    }));
  } catch (e) { mount(box, html`<p class="small muted">Couldn&#39;t load connected apps (${e.message}).</p>`); }
}

// ------------------------------------------------------------ Authenticator app
export async function paintAuthenticator() {
  const card = $("#auth-app-card"), box = $("#auth-app-body"); if (!box) return;
  try {
    const s = await api("/2fa/status");
    if (!s.featureEnabled) { card.style.display = "none"; return; }
    card.style.display = "";
    if (s.enabled) {
      mount(box, html`<p class="small muted">Signing in needs a code from your authenticator app. <b>${s.backupCodesLeft}</b> backup code${s.backupCodesLeft === 1 ? "" : "s"} left.</p><button class="btn secondary" id="tf-off">Turn off</button>`);
      $("#tf-off").addEventListener("click", openDisable);
    } else {
      mount(box, html`<p class="small muted">Add a second step to sign-in with an app like Google Authenticator, Authy or 1Password.</p><button class="btn" id="tf-on">Set up authenticator app</button>`);
      $("#tf-on").addEventListener("click", openSetup);
    }
  } catch { card.style.display = "none"; }
}

/** QR on a white card (readers need dark-on-light and a 4-module quiet zone, whatever the app theme). */
function qrHtml(text) {
  const qr = qrcode(0, "M");
  qr.addData(text);
  qr.make();
  const svg = qr.createSvgTag({ cellSize: 4, margin: 16, scalable: true }).replace("<svg ", '<svg style="display:block;width:100%;height:auto" role="img" aria-label="QR code for your authenticator app" ');
  return raw(`<div style="background:#fff;border-radius:12px;padding:4px;width:220px;max-width:100%;margin:8px auto">${svg}</div>`);
}

async function openSetup() {
  let setup;
  try { setup = await api("/2fa/setup", { method: "POST" }); } catch (e) { return toast(e.message, "error"); }
  const m = openModal({
    title: "Set up authenticator app",
    body: html`<ol class="small" style="padding-left:18px;line-height:1.7"><li>Open your authenticator app (Google Authenticator, Authy, 1Password…) and choose <b>Scan a QR code</b>.</li></ol>
      ${qrHtml(setup.otpauthUri)}
      <p class="small center"><a href="${setup.otpauthUri}">On this phone? Tap here to add it automatically</a></p>
      <details class="small" style="margin:8px 0"><summary>Can&#39;t scan? Enter the key by hand</summary>
        <div class="card" style="font-family:monospace;word-break:break-all;margin:8px 0">${setup.secret.match(/.{1,4}/g).join(" ")}</div></details>
      <p class="small" style="margin-bottom:6px">Then type the 6-digit code the app shows:</p>
      <input class="input" id="tf-confirm" inputmode="numeric" maxlength="6" autocomplete="one-time-code" placeholder="123456" aria-label="6-digit code"><div id="tf-err"></div>`,
    footer: html`<button class="btn secondary" id="tf-cancel" type="button">Cancel</button><button class="btn" id="tf-go" type="button">Turn on</button>`,
  });
  $("#tf-cancel", m.el).addEventListener("click", () => m.close());
  $("#tf-go", m.el).addEventListener("click", async (e) => {
    const b = e.currentTarget, code = $("#tf-confirm", m.el).value.trim();
    if (!code) return;
    b.disabled = true;
    try { const r = await api("/2fa/confirm", { method: "POST", body: { code } }); m.close(); showBackupCodes(r.backupCodes); paintAuthenticator(); }
    catch (err) { $("#tf-err", m.el).innerHTML = `<div class="alert error">${esc(err.message)}</div>`; b.disabled = false; }
  });
}

function showBackupCodes(codes) {
  const m = openModal({
    title: "Save your backup codes",
    body: html`<p class="small">Each code works <b>once</b> if you lose your phone. Store them somewhere safe. <b>They won&#39;t be shown again.</b></p>
      <div class="card" style="font-family:monospace;columns:2;line-height:1.9">${codes.map((c) => html`<div>${c}</div>`)}</div>`,
    footer: html`<button class="btn secondary" id="bc-copy" type="button">Copy</button><button class="btn" id="bc-done" type="button">I&#39;ve saved them</button>`,
  });
  $("#bc-copy", m.el).addEventListener("click", async () => { try { await navigator.clipboard.writeText(codes.join("\n")); toast("Copied", "success"); } catch { toast("Select and copy the codes manually", "error"); } });
  $("#bc-done", m.el).addEventListener("click", () => m.close());
}

function openDisable() {
  const m = openModal({
    title: "Turn off authenticator app?",
    body: html`<p class="small">Enter your password and a current code (or a backup code).</p>
      <input class="input" id="td-pw" type="password" autocomplete="current-password" placeholder="Password" aria-label="Password" style="margin-bottom:8px">
      <input class="input" id="td-code" autocomplete="one-time-code" maxlength="12" placeholder="Code" aria-label="Code"><div id="td-err"></div>`,
    footer: html`<button class="btn secondary" id="td-cancel" type="button">Cancel</button><button class="btn danger" id="td-go" type="button">Turn off</button>`,
  });
  $("#td-cancel", m.el).addEventListener("click", () => m.close());
  $("#td-go", m.el).addEventListener("click", async (e) => {
    const b = e.currentTarget; b.disabled = true;
    try { await api("/2fa/disable", { method: "POST", body: { password: $("#td-pw", m.el).value, code: $("#td-code", m.el).value.trim() } }); m.close(); toast("Authenticator app turned off", "success"); paintAuthenticator(); }
    catch (err) { $("#td-err", m.el).innerHTML = `<div class="alert error">${esc(err.message)}</div>`; b.disabled = false; }
  });
}

// ------------------------------------------------------------ Notifications (Web Push). Hidden unless an admin configured it.
const b64ToBytes = (b64) => { const p = "=".repeat((4 - (b64.length % 4)) % 4), r = atob((b64 + p).replace(/-/g, "+").replace(/_/g, "/")); return Uint8Array.from(r, (c) => c.charCodeAt(0)); };

export async function paintNotifications() {
  const card = $("#notif-card"), box = $("#notif-body"); if (!box) return;
  const hide = () => { card.style.display = "none"; };
  if (!("serviceWorker" in navigator && "PushManager" in window && "Notification" in window)) return hide();
  let cfg;
  try { cfg = await api("/push/config"); } catch { return hide(); }
  if (!cfg.enabled) return hide();
  let reg;
  try { reg = await Promise.race([navigator.serviceWorker.ready, new Promise((_, rej) => setTimeout(rej, 3000))]); } catch { return hide(); }
  card.style.display = "";
  const sub = await reg.pushManager.getSubscription();
  if (sub) {
    mount(box, html`<p class="small muted">Notifications are on for this device. You&#39;ll be alerted about new messages even when S-Chat is closed.</p><button class="btn secondary" id="push-off">Turn off</button>`);
    $("#push-off").addEventListener("click", async (e) => {
      e.currentTarget.disabled = true;
      try { await api("/push/unsubscribe", { method: "POST", body: { endpoint: sub.endpoint } }); await sub.unsubscribe(); toast("Notifications turned off", "success"); }
      catch (err) { toast(err.message, "error"); }
      paintNotifications();
    });
  } else if (Notification.permission === "denied") {
    mount(box, html`<p class="small muted">Notifications are blocked for this site in your browser settings. Allow them there, then come back.</p>`);
  } else {
    mount(box, html`<p class="small muted">Get alerted about new messages when S-Chat is closed. The alert shows who wrote, not what they said.</p><button class="btn" id="push-on">Turn on notifications</button>`);
    $("#push-on").addEventListener("click", async (e) => {
      const b = e.currentTarget; b.disabled = true;
      try {
        if ((await Notification.requestPermission()) !== "granted") { toast("Notifications weren't allowed", "error"); b.disabled = false; return; }
        const s = await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: b64ToBytes(cfg.publicKey) });
        const j = s.toJSON();
        await api("/push/subscribe", { method: "POST", body: { endpoint: j.endpoint, p256dh: j.keys.p256dh, auth: j.keys.auth } });
        toast("Notifications are on", "success");
      } catch (err) { toast(err.message || "Couldn't turn on notifications", "error"); }
      paintNotifications();
    });
  }
}
