// Super-admin "Platform settings" tab: feature switches. Everything is off until switched on here.
import { html, raw, $, $$, esc, mount } from "../core/util.js";
import { api } from "../core/api.js";
import { toast, spinnerBlock, openModal, confirmDialog } from "../core/ui.js";

export async function paintPlatform(root) {
  if (!root) return;
  mount(root, spinnerBlock());
  try {
    const list = await api("/superadmin/settings");
    mount(root, html`<p class="small muted">Feature switches. Each one is off until you turn it on. Changes apply within seconds and are recorded in the audit log.</p>
      ${list.map((f) => html`<div class="card"><label class="check" style="align-items:flex-start"><input type="checkbox" data-key="${f.key}" ${f.enabled ? raw("checked") : ""}><span><b>${f.label}</b><br><span class="small muted">${f.description}</span></span></label></div>`)}`);
    $$("[data-key]", root).forEach((cb) => cb.addEventListener("change", async () => {
      cb.disabled = true;
      try { await api(`/superadmin/settings/${cb.dataset.key}`, { method: "PUT", body: { enabled: cb.checked } }); toast(cb.checked ? "Turned on" : "Turned off", "success"); }
      catch (e) { cb.checked = !cb.checked; toast(e.message, "error"); }
      cb.disabled = false;
    }));
  } catch (e) { mount(root, html`<div class="alert error">${e.message}</div>`); }
}

// ---------------------------------------------------------------- Developers (raise limits, suspend / restore)
const when = (iso) => (iso ? new Date(iso).toLocaleString([], { dateStyle: "medium", timeStyle: "short" }) : "never");
let devQuery = "";

export async function paintDevelopers(root, page = 0) {
  if (!root) return;
  mount(root, html`<div style="display:flex;gap:8px;margin-bottom:12px"><input class="input" id="dev-q" placeholder="Search developers by email or name" value="${devQuery}" aria-label="Search developers"><button class="btn" id="dev-go">Search</button></div><div id="dev-list">${spinnerBlock()}</div>`);
  const run = () => { devQuery = $("#dev-q", root).value.trim(); paintDevelopers(root, 0); };
  $("#dev-go", root).addEventListener("click", run);
  $("#dev-q", root).addEventListener("keydown", (e) => e.key === "Enter" && run());
  const box = $("#dev-list", root);
  try {
    const r = await api(`/superadmin/developers?page=${page}${devQuery ? "&q=" + encodeURIComponent(devQuery) : ""}`);
    if (!r.items.length) return mount(box, html`<p class="small muted">No developers found.</p>`);
    mount(box, html`<p class="small muted">${r.total} developer${r.total === 1 ? "" : "s"}</p>
      ${r.items.map((d) => html`<div class="card" data-dev="${d.id}">
        <div style="display:flex;justify-content:space-between;gap:10px;align-items:flex-start;flex-wrap:wrap">
          <div><b>${d.name}</b> ${d.enabled ? "" : html`<span class="pill">Suspended</span>`} ${d.emailVerified ? "" : html`<span class="pill">Email unverified</span>`}
            <div class="small muted">${d.email}</div>
            <div class="small muted">${d.activeKeys} active key${d.activeKeys === 1 ? "" : "s"} · ${d.codes24h} codes today · ${d.codes30d} in 30 days · last sign-in ${when(d.lastLoginAt)}</div>
            ${d.suspendedReason ? html`<div class="small" style="color:var(--danger,#e5484d)">Reason: ${d.suspendedReason}</div>` : ""}</div>
          <button class="btn sm secondary" data-manage="${d.id}">Manage</button>
        </div><div class="dev-detail" style="display:none"></div></div>`)}
      <div style="display:flex;gap:8px;justify-content:center;margin-top:8px">
        ${r.page > 0 ? html`<button class="btn sm secondary" id="dev-prev">Previous</button>` : ""}
        ${r.page + 1 < r.totalPages ? html`<button class="btn sm secondary" id="dev-next">Next</button>` : ""}</div>`);
    $("#dev-prev", box)?.addEventListener("click", () => paintDevelopers(root, page - 1));
    $("#dev-next", box)?.addEventListener("click", () => paintDevelopers(root, page + 1));
    $$("[data-manage]", box).forEach((b) => b.addEventListener("click", () => toggleDetail(b, root, page)));
  } catch (e) { mount(box, html`<div class="alert error">${e.message}</div>`); }
}

async function toggleDetail(btn, root, page) {
  const card = btn.closest("[data-dev]"), pane = $(".dev-detail", card);
  if (pane.style.display !== "none") { pane.style.display = "none"; btn.textContent = "Manage"; return; }
  pane.style.display = ""; btn.textContent = "Close"; mount(pane, spinnerBlock());
  try {
    const d = await api(`/superadmin/developers/${card.dataset.dev}`);
    mount(pane, html`<hr style="border:0;border-top:1px solid var(--border,#2a3a5e);margin:12px 0">
      ${d.keys.length ? d.keys.map((k) => html`<div style="padding:8px 0">
          <div><b>${k.appName}</b> ${k.revokedAt ? html`<span class="pill">Revoked</span>` : ""} <span class="small muted"><code>${k.prefix}…</code> · last used ${when(k.lastUsedAt)}</span></div>
          <div class="small muted">${k.sent24h} of ${k.dailyLimit} codes used in the last 24 h</div>
          ${k.revokedAt ? "" : html`<div style="display:flex;gap:8px;margin-top:6px;align-items:center"><input class="input" type="number" min="1" max="100000" value="${k.dailyLimit}" data-limit="${k.id}" style="max-width:140px" aria-label="Daily limit for ${k.appName}"><button class="btn sm" data-save="${k.id}">Save limit</button></div>`}</div>`)
        : html`<p class="small muted">No API keys yet.</p>`}
      <div style="margin-top:10px">${d.developer.enabled
        ? html`<button class="btn sm danger" data-suspend="${d.developer.id}">Suspend developer</button>`
        : html`<button class="btn sm" data-restore="${d.developer.id}">Restore developer</button>`}</div>`);
    $$("[data-save]", pane).forEach((b) => b.addEventListener("click", async () => {
      const v = Number($(`[data-limit="${b.dataset.save}"]`, pane).value);
      b.disabled = true;
      try { await api(`/superadmin/developers/keys/${b.dataset.save}/limit`, { method: "PUT", body: { dailyLimit: v } }); toast("Limit updated", "success"); }
      catch (e) { toast(e.message, "error"); }
      b.disabled = false;
    }));
    $("[data-suspend]", pane)?.addEventListener("click", () => {
      const m = openModal({
        title: "Suspend developer?",
        body: html`<p class="small">Their API keys stop working immediately and they are signed out of the portal. You can restore them later. The reason is shown to them when they try to sign in.</p>
          <input class="input" id="sus-reason" maxlength="200" placeholder="Reason (optional)" aria-label="Reason">`,
        footer: html`<button class="btn secondary" id="sus-cancel" type="button">Cancel</button><button class="btn danger" id="sus-go" type="button">Suspend</button>`,
      });
      $("#sus-cancel", m.el).addEventListener("click", () => m.close());
      $("#sus-go", m.el).addEventListener("click", async (e) => {
        e.currentTarget.disabled = true;
        try { await api(`/superadmin/developers/${card.dataset.dev}/suspend`, { method: "POST", body: { reason: $("#sus-reason", m.el).value.trim() } }); m.close(); toast("Developer suspended", "success"); paintDevelopers(root, page); }
        catch (err) { toast(err.message, "error"); e.currentTarget.disabled = false; }
      });
    });
    $("[data-restore]", pane)?.addEventListener("click", async () => {
      if (!(await confirmDialog({ title: "Restore developer?", message: "Their API keys and portal access will work again.", confirmText: "Restore" }))) return;
      try { await api(`/superadmin/developers/${card.dataset.dev}/restore`, { method: "POST" }); toast("Developer restored", "success"); paintDevelopers(root, page); }
      catch (e) { toast(e.message, "error"); }
    });
  } catch (e) { mount(pane, html`<div class="alert error">${e.message}</div>`); }
}

// ---------------------------------------------------------------- Setup checklist
const COLORS = { ok: "#2ecc8f", crit: "#ff6b6b", warn: "#ffc857", info: "#6b7fa8" };
const LABELS = { ok: "Ready", crit: "Needs action", warn: "Not set yet", info: "Info" };
const kind = (c) => (c.ok ? "ok" : c.severity === "CRITICAL" ? "crit" : c.severity === "WARNING" ? "warn" : "info");
const rank = (c) => ({ crit: 0, warn: 1, info: 2, ok: 3 })[kind(c)];

export async function paintSetup(root) {
  if (!root) return;
  mount(root, spinnerBlock());
  try {
    const o = await api("/superadmin/setup");
    const items = [...o.checks].sort((a, b) => rank(a) - rank(b));
    const summary = o.needsAttention
      ? `${o.needsAttention} thing${o.needsAttention === 1 ? "" : "s"} not configured yet.`
      : "Everything important is set up.";
    mount(root, html`<p class="small muted"><b>${summary}</b> Nothing here stops S-Chat from working: any feature that isn&#39;t set up simply stays off until you add its settings in Render → Environment and redeploy.</p>
      ${items.map((c) => html`<div class="card" style="border-left:4px solid ${COLORS[kind(c)]}">
        <div style="display:flex;justify-content:space-between;gap:10px;flex-wrap:wrap;align-items:center"><b>${c.title}</b><span class="pill">${LABELS[kind(c)]}</span></div>
        <div class="small muted" style="margin-top:4px">${c.detail}</div>
        ${c.ok ? "" : html`<div class="small" style="margin-top:6px"><b>How to fix:</b> ${c.fix}</div>`}
        ${!c.ok && c.id === "push" ? html`<button class="btn sm secondary" data-gen style="margin-top:8px">Generate keys</button>` : ""}
      </div>`)}`);
    $("[data-gen]", root)?.addEventListener("click", async (e) => {
      const b = e.currentTarget; b.disabled = true;
      try {
        const k = await api("/superadmin/setup/vapid-keys", { method: "POST" });
        const text = `PUSH_VAPID_PUBLIC=${k.PUSH_VAPID_PUBLIC}\nPUSH_VAPID_PRIVATE=${k.PUSH_VAPID_PRIVATE}`;
        const m = openModal({
          title: "Web Push keys",
          body: html`<p class="small">Paste both lines into <b>Render → Environment</b>, then redeploy. <b>Keep the private key secret.</b> It isn&#39;t stored anywhere, so this is the only time you&#39;ll see it.</p>
            <pre style="white-space:pre-wrap;word-break:break-all;font-size:12px" class="card">${text}</pre>`,
          footer: html`<button class="btn secondary" id="vk-copy" type="button">Copy both lines</button><button class="btn" id="vk-done" type="button">Done</button>`,
        });
        $("#vk-copy", m.el).addEventListener("click", async () => { try { await navigator.clipboard.writeText(text); toast("Copied", "success"); } catch { toast("Select and copy the text manually", "error"); } });
        $("#vk-done", m.el).addEventListener("click", () => m.close());
      } catch (err) { toast(err.message, "error"); }
      b.disabled = false;
    });
  } catch (e) { mount(root, html`<div class="alert error">${e.message}</div>`); }
}

/** Puts a count badge on the Setup tab and a banner above the page when something isn't configured. Silent when all is well. */
export async function setupAlert(bar, adm, openSetup) {
  try {
    const o = await api("/superadmin/setup");
    if (!o.needsAttention) return;
    const color = o.critical ? COLORS.crit : COLORS.warn;
    const tab = bar.querySelector('[data-m="setup"]');
    if (tab) tab.insertAdjacentHTML("beforeend", ` <span class="pill" style="background:${color};color:#111">${Number(o.needsAttention)}</span>`);
    const banner = document.createElement("div");
    banner.className = "card"; banner.id = "setup-banner"; banner.style.borderLeft = `4px solid ${color}`;
    banner.innerHTML = `<div style="display:flex;justify-content:space-between;gap:10px;align-items:center;flex-wrap:wrap"><span><b>${Number(o.needsAttention)} setup item${o.needsAttention === 1 ? "" : "s"} not configured yet.</b> <span class="small muted">The app keeps working; those features just stay off.</span></span><button class="btn sm secondary" type="button">Review</button></div>`;
    banner.querySelector("button").addEventListener("click", openSetup);
    adm.before(banner);
  } catch { /* the checklist is advisory; never block the admin page */ }
}
