
/* ---- Configure for your deployment ---- */
// The API address comes from the app's own /js/config.js, so there is one place to change it.
const DEV_CONFIG = { apiBase: (window.S_CHAT_CONFIG && window.S_CHAT_CONFIG.API_BASE_URL) || "https://s-chat-u8fs.onrender.com/api" };

(() => {
  const $ = (s) => document.querySelector(s), API = DEV_CONFIG.apiBase.replace(/\/+$/, "");
  let mode = "in", token = null, qt = "c", timer = null, feats = {}, curDev = null;
  try { token = sessionStorage.getItem("sc_dev"); } catch {}

  async function api(path, method, body) {
    let r, d = null;
    try {
      r = await fetch(API + path, { method: method || "GET", headers: Object.assign({ "Content-Type": "application/json" }, token ? { Authorization: "Bearer " + token } : {}), body: body ? JSON.stringify(body) : undefined });
    } catch { throw new Error("Can’t reach the server. Check your connection."); }
    if (r.status === 204) return null;
    try { d = await r.json(); } catch {}
    if (r.status === 401 && token && path !== "/dev/auth/login") { signOut(); throw new Error("Your session expired. Please sign in again."); }
    if (!r.ok) throw new Error((d && d.messages && d.messages[0]) || (d && d.message) || "Something went wrong. Please try again.");
    return d;
  }
  const el = (t, c, x) => { const e = document.createElement(t); if (c) e.className = c; if (x != null) e.textContent = x; return e; };
  const when = (iso) => iso ? new Date(iso).toLocaleString([], { dateStyle: "medium", timeStyle: "short" }) : "never";

  const info = (m) => { $("#ae").textContent = m; $("#ae").style.color = "var(--ok)"; };
  function setMode(m) {
    mode = m;
    $("#tIn").setAttribute("aria-selected", m === "in"); $("#tUp").setAttribute("aria-selected", m === "up");
    $("#tabs").hidden = !(m === "in" || m === "up");
    $("#nameRow").hidden = m !== "up"; $("#pwRow").hidden = m === "fp"; $("#codeRow").hidden = m !== "rp";
    $("#go").textContent = { in: "Sign in", up: "Create account", fp: "Email me a code", rp: "Reset password" }[m];
    $("#pwLabel").firstChild.textContent = m === "rp" ? "New password " : "Password ";
    $("#pwHint").textContent = m === "up" || m === "rp" ? "(10+ characters, letters and numbers)" : "";
    $("#pw").autocomplete = m === "in" ? "current-password" : "new-password";
    $("#fpRow").hidden = !(feats.devEmailVerification && (m === "in" || m === "fp" || m === "rp"));
    $("#fp").textContent = m === "in" ? "Forgot your password?" : "Back to sign in";
    $("#ae").textContent = ""; $("#ae").style.color = "";
  }
  $("#tIn").onclick = () => setMode("in"); $("#tUp").onclick = () => setMode("up");
  $("#fp").onclick = () => setMode(mode === "in" ? "fp" : "in");

  $("#f").addEventListener("submit", async (e) => {
    e.preventDefault();
    const email = $("#em").value.trim(), password = $("#pw").value, name = $("#name").value.trim(), code = $("#cd").value.trim();
    const missing = mode === "fp" ? !email : mode === "rp" ? !email || !/^\d{6}$/.test(code) || !password : !email || !password || (mode === "up" && !name);
    if (missing) return ($("#ae").textContent = mode === "rp" ? "Enter your email, the 6-digit code and a new password." : "Please fill in every field.");
    $("#go").disabled = true; $("#ae").textContent = ""; $("#ae").style.color = "";
    try {
      token = null;
      if (mode === "fp") {
        await api("/dev/auth/forgot-password", "POST", { email }); setMode("rp"); info("If that email has an account, a code is on its way.");
      } else if (mode === "rp") {
        await api("/dev/auth/reset-password", "POST", { email, code, password }); $("#pw").value = ""; $("#cd").value = ""; setMode("in"); info("Password updated. Sign in with your new password.");
      } else {
        const s = await api(mode === "in" ? "/dev/auth/login" : "/dev/auth/signup", "POST", mode === "in" ? { email, password } : { email, password, name });
        token = s.token; try { sessionStorage.setItem("sc_dev", token); } catch {}
        $("#pw").value = ""; start(s.developer);
      }
    } catch (err) { $("#ae").textContent = err.message; }
    $("#go").disabled = false;
  });

  function showBanner() {
    $("#vb").hidden = !(feats.devEmailVerification && curDev && curDev.emailVerified === false);
    $("#vbEmail").textContent = curDev ? curDev.email : "";
  }
  $("#vbGo").onclick = async () => {
    const code = $("#vbCode").value.trim(); $("#vbErr").style.color = ""; $("#vbErr").textContent = "";
    if (!/^\d{6}$/.test(code)) return ($("#vbErr").textContent = "Enter the 6-digit code.");
    $("#vbGo").disabled = true;
    try { await api("/dev/auth/verify-email", "POST", { email: curDev.email, code }); curDev.emailVerified = true; $("#vbCode").value = ""; showBanner(); }
    catch (e) { $("#vbErr").textContent = e.message; }
    $("#vbGo").disabled = false;
  };
  $("#vbResend").onclick = async () => {
    try { await api("/dev/auth/resend-verification", "POST", { email: curDev.email }); $("#vbErr").style.color = "var(--ok)"; $("#vbErr").textContent = "Code sent. Check your inbox."; }
    catch (e) { $("#vbErr").style.color = ""; $("#vbErr").textContent = e.message; }
  };

  function start(dev) {
    $("#auth").hidden = true; $("#dash").hidden = false; $("#who").hidden = false;
    curDev = dev; $("#email").textContent = dev.email; showBanner(); loadKeys(); loadWebhooks(); drawCode();
  }
  function signOut() {
    token = null; try { sessionStorage.removeItem("sc_dev"); } catch {}
    curDev = null; $("#vb").hidden = true; $("#whRv").hidden = true;
    $("#dash").hidden = true; $("#who").hidden = true; $("#auth").hidden = false; $("#rv").hidden = true;
  }
  $("#out").onclick = signOut;

  async function loadKeys() {
    try {
      const list = await api("/dev/keys"), box = $("#keys"); box.textContent = "";
      const active = list.filter((k) => !k.revokedAt);
      $("#sKeys").textContent = active.length;
      $("#sSent").textContent = active.reduce((a, k) => a + k.sent24h, 0);
      $("#sOk").textContent = active.reduce((a, k) => a + k.verified24h, 0);
      if (!list.length) box.appendChild(el("p", "meta", "No keys yet. Create your first one above."));
      list.forEach((k) => {
        const row = el("div", "key"), left = el("div"), top = el("div", "n", k.appName);
        top.appendChild(el("span", "pill" + (k.revokedAt ? " off" : ""), k.revokedAt ? "Revoked" : "Active"));
        if (k.sandbox) top.appendChild(el("span", "pill", "Test"));
        left.appendChild(top);
        left.appendChild(el("code", "meta", k.prefix + "••••••••••••••••"));
        left.appendChild(el("div", "meta", "Created " + when(k.createdAt) + " · last used " + when(k.lastUsedAt)));
        left.appendChild(el("div", "meta", k.sent24h + " / " + k.dailyLimit + " codes today · " + k.verified24h + " verified · " + k.sent30d + " sent in 30 days"));
        row.appendChild(left);
        if (!k.revokedAt) {
          const b = el("button", "ghost danger", "Revoke");
          b.onclick = () => {
            if (b.dataset.arm) { b.disabled = true; api("/dev/keys/" + k.id, "DELETE").then(loadKeys).catch((e) => { $("#ke").textContent = e.message; b.disabled = false; }); return; }
            b.dataset.arm = 1; b.textContent = "Tap again to confirm"; setTimeout(() => { delete b.dataset.arm; b.textContent = "Revoke"; }, 4000);
          };
          row.appendChild(b);
        }
        box.appendChild(row);
      });
    } catch (e) { $("#ke").textContent = e.message; }
  }

  $("#mk").onclick = async () => {
    const appName = $("#app").value.trim(); $("#ke").textContent = "";
    if (!appName) return ($("#ke").textContent = "Enter an app name first.");
    $("#mk").disabled = true;
    try {
      const r = await api("/dev/keys", "POST", { appName, sandbox: $("#sbx").checked });
      $("#rvKey").textContent = r.key; $("#rv").hidden = false; $("#app").value = ""; loadKeys();
    } catch (e) { $("#ke").textContent = e.message; }
    $("#mk").disabled = false;
  };
  $("#cp").onclick = async () => {
    try { await navigator.clipboard.writeText($("#rvKey").textContent); $("#cp").textContent = "Copied ✓"; }
    catch { $("#cp").textContent = "Select the key and copy it manually"; }
    clearTimeout(timer); timer = setTimeout(() => ($("#cp").textContent = "Copy key"), 2500);
  };

  // ---- webhooks
  async function loadWebhooks() {
    const box = $("#whList"); box.textContent = "";
    $("#whDoc").textContent = `const crypto = require("crypto");
function verify(secret, header, rawBody) {          // header = req.headers["x-schat-signature"]
  const p = Object.fromEntries(header.split(",").map((s) => s.split("=")));
  if (Math.abs(Date.now() / 1000 - Number(p.t)) > 300) return false;   // reject replays
  const expected = crypto.createHmac("sha256", secret).update(p.t + "." + rawBody).digest("hex");
  return crypto.timingSafeEqual(Buffer.from(expected), Buffer.from(p.v1));
}`;
    try {
      const list = await api("/dev/webhooks");
      if (!list.length) box.appendChild(el("p", "meta", "No webhooks yet."));
      list.forEach((w) => {
        const row = el("div", "key"), left = el("div"), top = el("div", "n", w.url);
        top.style.wordBreak = "break-all";
        top.appendChild(el("span", "pill" + (w.enabled ? "" : " off"), w.enabled ? "Active" : "Disabled"));
        left.appendChild(top);
        left.appendChild(el("div", "meta", (w.lastStatus ? "Last response " + w.lastStatus : "No deliveries yet") + (w.lastAttemptAt ? " · " + when(w.lastAttemptAt) : "") + (w.failureCount ? " · " + w.failureCount + " recent failure(s)" : "")));
        if (w.disabledReason) left.appendChild(el("div", "meta", w.disabledReason + ". Delete and re-add it once your endpoint is fixed."));
        row.appendChild(left);
        const acts = el("div"); acts.style.display = "flex"; acts.style.gap = "8px";
        const t = el("button", "ghost", "Send test");
        t.onclick = async () => {
          t.disabled = true; t.textContent = "Sending…";
          try { const r = await api("/dev/webhooks/" + w.id + "/test", "POST"); t.textContent = r.ok ? "✓ " + r.message : "✗ " + r.message; }
          catch (e) { t.textContent = "✗ " + e.message; }
          setTimeout(loadWebhooks, 3500);
        };
        const d = el("button", "ghost danger", "Delete");
        d.onclick = () => {
          if (d.dataset.arm) { d.disabled = true; api("/dev/webhooks/" + w.id, "DELETE").then(loadWebhooks).catch((e) => { $("#whErr").textContent = e.message; d.disabled = false; }); return; }
          d.dataset.arm = 1; d.textContent = "Tap again to confirm"; setTimeout(() => { delete d.dataset.arm; d.textContent = "Delete"; }, 4000);
        };
        if (w.enabled) acts.appendChild(t);
        acts.appendChild(d); row.appendChild(acts); box.appendChild(row);
      });
    } catch (e) { $("#whErr").textContent = e.message; }
  }
  $("#whAdd").onclick = async () => {
    const url = $("#whUrl").value.trim(); $("#whErr").textContent = "";
    if (!url) return ($("#whErr").textContent = "Enter your endpoint URL first.");
    $("#whAdd").disabled = true;
    try { const r = await api("/dev/webhooks", "POST", { url }); $("#whSecret").textContent = r.secret; $("#whRv").hidden = false; $("#whUrl").value = ""; loadWebhooks(); }
    catch (e) { $("#whErr").textContent = e.message; }
    $("#whAdd").disabled = false;
  };
  $("#whCp").onclick = async () => {
    try { await navigator.clipboard.writeText($("#whSecret").textContent); $("#whCp").textContent = "Copied ✓"; } catch { $("#whCp").textContent = "Select the secret and copy it manually"; }
    setTimeout(() => ($("#whCp").textContent = "Copy secret"), 2500);
  };

  function drawCode() {
    $("#qC").setAttribute("aria-selected", qt === "c"); $("#qN").setAttribute("aria-selected", qt === "n");
    const A = API;
    $("#code").textContent = qt === "c"
? `# 1) Send a code to the user's S-Chat inbox
curl -X POST ${A}/v1/otp/send \\
  -H "Authorization: Bearer $SCHAT_API_KEY" \\
  -H "Content-Type: application/json" \\
  -d '{"user":"alice","purpose":"login"}'

# 2) Check the code the user typed
curl -X POST ${A}/v1/otp/verify \\
  -H "Authorization: Bearer $SCHAT_API_KEY" \\
  -H "Content-Type: application/json" \\
  -d '{"requestId":"<requestId from step 1>","code":"123456"}'`
: `const call = (path, body) =>
  fetch("${A}/v1/otp/" + path, {
    method: "POST",
    headers: { Authorization: "Bearer " + process.env.SCHAT_API_KEY, "Content-Type": "application/json" },
    body: JSON.stringify(body),
  }).then((r) => r.json());

// 1) the user gives you their S-Chat username
const sent = await call("send", { user: "alice", purpose: "login" });
if (sent.error === "user_not_found") { /* offer sign-up or another method */ }

// 2) later, check the code they typed
const res = await call("verify", { requestId: sent.requestId, code });
if (res.valid) { /* res.sub = stable ID for this person in YOUR app */ }`;
  }
  $("#qC").onclick = () => { qt = "c"; drawCode(); }; $("#qN").onclick = () => { qt = "n"; drawCode(); };

  // Which optional features the super admin has switched on (email verification & reset are off by default).
  api("/public/features").then((f) => { feats = f || {}; }).catch(() => {}).finally(() => {
    setMode("in");
    if (token) api("/dev/me").then(start).catch(() => signOut());
  });
})();
