// A group chat screen. Mirrors views/conversation.js (same markup and styles) and adds what groups need:
// sender names, @mentions, "read by", per-message reactions from many people, and admin delete.
import { html, raw, $, $$, mount, esc, avatar, fmtTime, fmtDayLabel, safeUrl, isImage, isVideo, isAudio, fileName, debounce } from "../core/util.js";
import { state, bus } from "../core/state.js";
import { icon, ICONS, openMenu, openModal, confirmDialog, toast, emptyState } from "../core/ui.js";
import { upload } from "../core/api.js";
import { navigate } from "../router.js";
import * as groups from "../core/groups.js";
import { mainEl, renderList } from "./shell.js";
import { EMOJIS, leaveConversation } from "./conversation.js";
import { groupAvatar, openGroupInfo, openMessageInfo } from "./group-ui.js";

const MAX_UPLOAD_MB = 50;
let cleanups = [];
const disposeAll = () => { cleanups.splice(0).forEach((f) => f()); };
export function leaveGroupConversation() { disposeAll(); state.activeGroupId = null; }

// A stable colour per sender so a busy group is easy to follow.
const hue = (id) => { let h = 0; for (const c of String(id)) h = (h * 31 + c.charCodeAt(0)) % 360; return h; };

export async function renderGroupConversation(gid) {
  disposeAll();
  leaveConversation(); // dispose a direct-chat screen that may still be mounted
  const main = mainEl();
  let g = groups.groupById(gid);
  if (!g) { try { await groups.loadGroups(); } catch { /* handled below */ } g = groups.groupById(gid); }
  if (!g) {
    state.activeGroupId = null;
    mount(main, html`<div class="no-chat">${emptyState("users", "Group not found", "This group doesn't exist, or you're no longer a member.", html`<button class="btn" id="nf-back">Back to chats</button>`)}</div>`);
    $("#nf-back").addEventListener("click", () => navigate("/app"));
    return;
  }
  state.activeChatId = null; state.activeGroupId = gid; renderList();
  let replyTo = null, editing = null, uploading = false, loadingMore = false;
  const me = () => state.me.id;

  mount(main, html`
    <header class="conv-head"><button class="icon-btn back-btn" id="back" aria-label="Back to chats">${icon("back")}</button>
      <div class="who-av" id="who" tabindex="0" role="button" aria-label="Group info">${groupAvatar(g, 40)}</div>
      <div class="who" style="flex:1" id="who2"><div class="name" id="g-name">${g.name}</div><div class="status" id="status"></div></div>
      <button class="icon-btn" id="info" aria-label="Group info" title="Group info">${icon("users")}</button></header>
    <div class="messages" id="msgs" aria-live="polite"></div>
    <div class="composer-wrap" style="position:relative">
      <div id="mention-pop" class="card hidden" style="position:absolute;left:12px;right:12px;bottom:100%;max-height:200px;overflow:auto;padding:4px;z-index:5"></div>
      <div id="ctx"></div><div id="up-progress" class="progress hidden"><i></i></div>
      <div class="emoji-panel hidden" id="emoji-panel"></div>
      <div class="composer"><button class="icon-btn" id="emoji" aria-label="Emoji">${icon("smile")}</button>
        <button class="icon-btn" id="attach" aria-label="Attach a file">${icon("clip")}</button><input type="file" id="file" class="hidden">
        <textarea id="input" rows="1" placeholder="Write a message" aria-label="Message" maxlength="5000"></textarea>
        <button class="icon-btn send-btn" id="send" aria-label="Send">${icon("send")}</button></div></div>`);
  renderList();
  const msgsEl = $("#msgs"), input = $("#input");
  const members = () => state.groupDetails.get(gid)?.members || [];
  const names = () => new Map(members().map((x) => [x.username.toLowerCase(), x]));

  // ---- header ------------------------------------------------------------------------------
  const paintHeader = () => {
    const cur = groups.groupById(gid); if (!cur) return;
    const typers = [...(state.groupTyping.get(gid)?.values() || [])].map((t) => t.name);
    const s = $("#status"); if (!s) return;
    if (typers.length) { s.className = "status online"; s.innerHTML = `${esc(typers.slice(0, 2).join(", "))}${typers.length > 2 ? " and others" : ""} typing <span class="typing-dots"><i></i><i></i><i></i></span>`; }
    else { s.className = "status"; s.textContent = `${cur.memberCount || members().length} members`; }
    const n = $("#g-name"); if (n) n.textContent = cur.name;
    const w = $("#who"); if (w) w.innerHTML = groupAvatar(cur, 40).s;
  };
  paintHeader();
  cleanups.push(bus.on("group-typing:" + gid, () => { paintHeader(); stickyScroll(); }), bus.on("chats", paintHeader), bus.on("group-details:" + gid, () => { paintHeader(); paint(); }));
  cleanups.push(bus.on("group-gone", (id) => { if (id === gid) navigate("/app", { replace: true }); }));

  // ---- message rendering ---------------------------------------------------------------------
  const nearBottom = () => msgsEl.scrollHeight - msgsEl.scrollTop - msgsEl.clientHeight < 120;
  const stickyScroll = () => { if (nearBottom()) msgsEl.scrollTop = msgsEl.scrollHeight; };
  const tick = (m) => {
    if (m.senderId !== me()) return "";
    if (m._failed) return '<span class="tick" title="Not sent" style="color:#fca5a5">!</span>';
    if (m._pending) return `<span class="tick" title="Sending">${ICONS.clock}</span>`;
    if (m.recipientCount > 0 && m.readByCount >= m.recipientCount) return `<span class="tick read" title="Read by everyone">${ICONS.checks}</span>`;
    if (m.readByCount > 0) return `<span class="tick" title="Read by ${m.readByCount} of ${m.recipientCount}">${ICONS.checks}</span>`;
    return `<span class="tick" title="Sent">${ICONS.check}</span>`;
  };
  const attachHtml = (u) => {
    const url = safeUrl(u); if (!url) return "";
    if (isImage(url)) return `<div class="attach"><img src="${esc(url)}" alt="Image attachment" data-zoom="${esc(url)}" loading="lazy"></div>`;
    if (isVideo(url)) return `<div class="attach"><video src="${esc(url)}" controls preload="metadata"></video></div>`;
    if (isAudio(url)) return `<div class="attach"><audio src="${esc(url)}" controls preload="none"></audio></div>`;
    return `<a class="file-chip" href="${esc(url)}" target="_blank" rel="noopener noreferrer" download>${ICONS.clip}<span>${esc(fileName(url))}</span></a>`;
  };
  /** Escapes the text, then highlights @names that belong to current members (the pattern can't match HTML characters). */
  const textHtml = (m) => {
    if (!m.content) return "";
    const known = names();
    return esc(m.content).replace(/(^|[^A-Za-z0-9_.])@([A-Za-z0-9_.]{2,32})/g, (all, pre, n) => {
      const x = known.get(n.toLowerCase()); if (!x) return all;
      const self = x.userId === me();
      return `${pre}<span class="mention" style="font-weight:600;${self ? "background:rgba(99,102,241,.28);border-radius:4px;padding:0 3px" : "color:#7ab8ff"}">@${n}</span>`;
    });
  };
  const replyHtml = (m) => {
    const r = m.replyTo; if (!r) return "";
    const text = r.deleted ? "Message deleted" : r.snippet || (r.attachmentUrl ? "Attachment" : "");
    return `<div class="reply-preview" data-goto="${esc(r.messageId)}"><b>${esc(r.senderId === me() ? "You" : r.senderName)}</b>${esc(String(text).slice(0, 120))}</div>`;
  };
  const reactionsHtml = (m) => {
    if (m.deleted || !m.reactions?.length) return "";
    const by = new Map();
    for (const r of m.reactions) { const e = by.get(r.reactionType) || { count: 0, mine: false }; e.count++; if (r.userId === me()) e.mine = true; by.set(r.reactionType, e); }
    return `<div class="reactions">${[...by].map(([t, e]) => `<button class="reaction ${e.mine ? "mine" : ""}" data-react="${esc(t)}" aria-label="${esc(t)} ${e.count}">${esc(t)} ${e.count}</button>`).join("")}</div>`;
  };
  const msgHtml = (m) => {
    const mine = m.senderId === me();
    const mentionedMe = !mine && !m.deleted && (m.mentions || []).includes(me());
    const who = mine || m.deleted ? "" : `<div class="small" style="font-weight:700;color:hsl(${hue(m.senderId)},65%,62%);margin-bottom:2px">${esc(m.senderName)}</div>`;
    const body = m.deleted ? `<div class="bubble deleted">🚫 This message was deleted</div>` :
      `<div class="bubble" ${mentionedMe ? 'style="box-shadow:0 0 0 2px rgba(99,102,241,.6)"' : ""}>${who}${replyHtml(m)}${attachHtml(m.attachmentUrl)}${textHtml(m)}<div class="foot">${m.editedAt ? "<span>edited</span>" : ""}<span>${esc(fmtTime(m.sentAt))}</span>${tick(m)}</div></div>`;
    const fail = m._failed ? `<div class="small" style="color:var(--danger);margin-top:2px"><button class="btn sm ghost" data-retry>Retry</button><button class="btn sm ghost" data-discard>Discard</button></div>` : "";
    return `<div class="msg ${mine ? "out" : "in"}" data-id="${esc(m.id)}"><div>${body}${reactionsHtml(m)}${fail}</div>${m._pending || m._failed ? "" : `<button class="icon-btn msg-menu-btn" data-menu aria-label="Message options">${ICONS.more}</button>`}</div>`;
  };
  const paint = () => {
    const list = state.groupMessages.get(gid);
    if (!list) { msgsEl.innerHTML = '<div class="splash"><span class="spinner"></span></div>'; return; }
    const keepBottom = nearBottom(), prevH = msgsEl.scrollHeight, prevTop = msgsEl.scrollTop;
    let out = state.groupHasMore.get(gid) ? `<button class="btn secondary sm load-more" id="load-more">Load earlier messages</button>` : "";
    if (!list.length) out += `<div class="no-chat">${emptyState("chat", "No messages yet", "Say hello to the group 👋").s}</div>`;
    let lastDay = "";
    for (const m of list) {
      const day = new Date(m.sentAt).toDateString();
      if (day !== lastDay) { out += `<div class="day-chip">${esc(fmtDayLabel(m.sentAt))}</div>`; lastDay = day; }
      out += msgHtml(m);
    }
    msgsEl.innerHTML = out;
    if (loadingMore) { msgsEl.scrollTop = msgsEl.scrollHeight - prevH + prevTop; loadingMore = false; }
    else if (keepBottom || !prevH) msgsEl.scrollTop = msgsEl.scrollHeight;
    else msgsEl.scrollTop = prevTop;
  };
  let pinned = true;
  msgsEl.addEventListener("scroll", () => { pinned = nearBottom(); }, { passive: true });
  msgsEl.addEventListener("load", (e) => { if (e.target.tagName === "IMG" && pinned) msgsEl.scrollTop = msgsEl.scrollHeight; }, true);
  cleanups.push(bus.on("group:" + gid, paint));
  const findMsg = (id) => (state.groupMessages.get(gid) || []).find((m) => m.id === id);

  // ---- load: members first (names/mentions), then history ------------------------------------------
  paint();
  groups.loadDetails(gid).then(paint).catch(() => {});
  groups.loadHistory(gid, 0).then(() => { paint(); msgsEl.scrollTop = msgsEl.scrollHeight; groups.markRead(gid); })
    .catch((e) => { toast(e.message, "error"); state.groupMessages.set(gid, state.groupMessages.get(gid) || []); paint(); });
  const onVisible = () => { if (document.visibilityState === "visible") groups.markRead(gid); };
  document.addEventListener("visibilitychange", onVisible); cleanups.push(() => document.removeEventListener("visibilitychange", onVisible));

  let page = 0;
  msgsEl.addEventListener("click", async (e) => {
    if (e.target.closest("#load-more")) { loadingMore = true; page += 1; try { await groups.loadHistory(gid, page); } catch (err) { loadingMore = false; page -= 1; toast(err.message, "error"); } return; }
    const z = e.target.closest("[data-zoom]"); if (z) return openModal({ title: "Image", body: html`<img src="${z.dataset.zoom}" alt="" style="max-width:100%;border-radius:10px">`, footer: "" });
    const gt = e.target.closest("[data-goto]");
    if (gt) { const t = msgsEl.querySelector(`.msg[data-id="${CSS.escape(gt.dataset.goto)}"]`); if (t) { t.scrollIntoView({ block: "center", behavior: "smooth" }); t.animate([{ background: "rgba(99,102,241,.25)" }, { background: "transparent" }], 1200); } else toast("That message is older. Scroll up to load more.", "info"); return; }
    const row = e.target.closest(".msg"); const m = row && findMsg(row.dataset.id); if (!m) return;
    if (e.target.closest("[data-retry]")) return groups.retry(m);
    if (e.target.closest("[data-discard]")) return groups.discardFailed(m);
    const rc = e.target.closest("[data-react]"); if (rc) return react(m, rc.dataset.react);
    const mb = e.target.closest("[data-menu]"); if (mb) openMessageMenu(mb, m);
  });
  msgsEl.addEventListener("dblclick", (e) => { const row = e.target.closest(".msg"); const m = row && findMsg(row.dataset.id); if (m && !m.deleted && !m._pending) react(m, "\u2764\uFE0F"); });
  const menuFor = (row) => { const m = row && findMsg(row.dataset.id); if (m && !m._pending && !m._failed) openMessageMenu(row.querySelector(".bubble") || row, m); };
  msgsEl.addEventListener("contextmenu", (e) => { const row = e.target.closest(".msg"); if (row) { e.preventDefault(); menuFor(row); } });
  let lp = null;
  msgsEl.addEventListener("touchstart", (e) => { const row = e.target.closest(".msg"); if (row) lp = setTimeout(() => menuFor(row), 450); }, { passive: true });
  ["touchend", "touchmove", "touchcancel"].forEach((ev) => msgsEl.addEventListener(ev, () => clearTimeout(lp), { passive: true }));
  async function react(m, emoji) { try { await groups.react(m, emoji); } catch (err) { toast(err.message, "error"); } }

  function openMessageMenu(anchor, m) {
    const mine = m.senderId === me(), admin = groups.groupById(gid)?.myRole === "ADMIN";
    const canEdit = mine && !m.deleted && m.content && Date.now() - Date.parse(m.sentAt) < (window.S_CHAT_CONFIG.EDIT_WINDOW_MINUTES || 15) * 60000;
    const items = [];
    if (!m.deleted) {
      items.push({ label: "Reply", icon: "reply", onClick: () => setReply(m) });
      if (m.content) items.push({ label: "Copy text", icon: "copy", onClick: () => navigator.clipboard.writeText(m.content).then(() => toast("Copied", "success"), () => toast("Copy failed", "error")) });
      if (canEdit) items.push({ label: "Edit", icon: "edit", onClick: () => startEdit(m) });
      if (mine) items.push({ label: "Message info", icon: "check", onClick: () => openMessageInfo(gid, m) });
    }
    if (!m.deleted && (mine || admin)) {
      items.push({ label: mine ? "Delete for everyone" : "Delete (admin)", icon: "trash", danger: true, onClick: async () => {
        if (await confirmDialog({ title: "Delete this message?", message: mine ? "It's removed for everyone in the group." : "As an admin you can remove this for everyone in the group.", confirmText: "Delete", danger: true })) {
          try { await groups.deleteMessage(m); } catch (e) { toast(e.message, "error"); }
        }
      } });
    }
    if (!items.length) return;
    openMenu(anchor, items, m.deleted ? {} : { quick: { emojis: groups.QUICK_REACTIONS, onPick: (em) => react(m, em) } });
  }

  // ---- composer ---------------------------------------------------------------------------------
  const ctx = $("#ctx");
  const paintCtx = () => {
    if (editing) ctx.innerHTML = `<div class="ctx-bar">${ICONS.edit}<div class="t"><b>Editing message</b> — ${esc(editing.content.slice(0, 80))}</div><button class="icon-btn" id="ctx-x" aria-label="Cancel">${ICONS.x}</button></div>`;
    else if (replyTo) ctx.innerHTML = `<div class="ctx-bar">${ICONS.reply}<div class="t"><b>Replying to ${replyTo.senderId === me() ? "yourself" : esc(replyTo.senderName)}</b> — ${esc((replyTo.content || "Attachment").slice(0, 80))}</div><button class="icon-btn" id="ctx-x" aria-label="Cancel">${ICONS.x}</button></div>`;
    else ctx.innerHTML = "";
    $("#ctx-x")?.addEventListener("click", () => { replyTo = null; editing = null; input.value = ""; autosize(); paintCtx(); });
  };
  const setReply = (m) => { editing = null; replyTo = m; paintCtx(); input.focus(); };
  const startEdit = (m) => { replyTo = null; editing = m; input.value = m.content; autosize(); paintCtx(); input.focus(); };
  const autosize = () => { input.style.height = "auto"; input.style.height = Math.min(input.scrollHeight, 140) + "px"; };

  // @mention picker: type "@" and a few letters, then choose a member
  const pop = $("#mention-pop");
  const closePop = () => { pop.classList.add("hidden"); pop.innerHTML = ""; };
  const updatePop = () => {
    const before = input.value.slice(0, input.selectionStart ?? input.value.length);
    const m = /(^|\s)@([A-Za-z0-9_.]{0,32})$/.exec(before);
    if (!m) return closePop();
    const q = m[2].toLowerCase();
    const hits = members().filter((x) => x.userId !== me() && x.username.toLowerCase().startsWith(q)).slice(0, 6);
    if (!hits.length) return closePop();
    pop.innerHTML = hits.map((x) => `<button type="button" class="row" data-mention="${esc(x.username)}" style="width:100%">${avatar({ username: x.username, profilePictureUrl: x.profilePictureUrl }, 28).s}<div class="meta"><div class="name">${esc(x.username)}</div></div></button>`).join("");
    pop.classList.remove("hidden");
  };
  pop.addEventListener("mousedown", (e) => e.preventDefault()); // keep the caret in the textarea
  pop.addEventListener("click", (e) => {
    const b = e.target.closest("[data-mention]"); if (!b) return;
    const caret = input.selectionStart ?? input.value.length, before = input.value.slice(0, caret), after = input.value.slice(caret);
    input.value = before.replace(/@([A-Za-z0-9_.]{0,32})$/, `@${b.dataset.mention} `) + after;
    closePop(); input.focus(); autosize();
  });

  const stopTyping = debounce(() => groups.notifyTyping(gid, false), 3000);
  input.addEventListener("input", () => { autosize(); updatePop(); if (input.value.trim()) { groups.notifyTyping(gid, true); stopTyping(); } });
  input.addEventListener("keydown", (e) => {
    if (e.key === "Enter" && !e.shiftKey && !e.isComposing) { e.preventDefault(); closePop(); submit(); }
    if (e.key === "Escape") { if (!pop.classList.contains("hidden")) closePop(); else if (editing || replyTo) $("#ctx-x")?.click(); }
  });
  $("#send").addEventListener("click", submit);
  async function submit() {
    const text = input.value.trim();
    if (!text || uploading) return;
    if (editing) {
      const target = editing;
      if (text === target.content) { editing = null; input.value = ""; paintCtx(); return; }
      try { await groups.editMessage(target, text); editing = null; input.value = ""; autosize(); paintCtx(); } catch (e) { toast(e.message, "error"); }
      return;
    }
    groups.sendMessage(gid, text, { replyTo });
    groups.notifyTyping(gid, false);
    replyTo = null; input.value = ""; autosize(); paintCtx(); input.focus();
    msgsEl.scrollTop = msgsEl.scrollHeight;
  }

  // emoji + attachments
  const panel = $("#emoji-panel");
  panel.innerHTML = EMOJIS.map((e) => `<button type="button" data-e="${e}">${e}</button>`).join("");
  $("#emoji").addEventListener("click", (e) => { e.stopPropagation(); panel.classList.toggle("hidden"); });
  panel.addEventListener("click", (e) => { const b = e.target.closest("[data-e]"); if (!b) return; const s = input.selectionStart ?? input.value.length; input.value = input.value.slice(0, s) + b.dataset.e + input.value.slice(input.selectionEnd ?? s); input.focus(); input.setSelectionRange(s + b.dataset.e.length, s + b.dataset.e.length); });
  const closePanel = (e) => { if (!panel.contains(e.target) && e.target.closest("#emoji") == null) panel.classList.add("hidden"); };
  document.addEventListener("click", closePanel); cleanups.push(() => document.removeEventListener("click", closePanel));
  $("#attach").addEventListener("click", () => $("#file").click());
  $("#file").addEventListener("change", async (e) => {
    const file = e.target.files[0]; e.target.value = ""; if (!file) return;
    if (file.size > MAX_UPLOAD_MB * 1024 * 1024) return toast(`That file is larger than ${MAX_UPLOAD_MB} MB.`, "error");
    uploading = true; const bar = $("#up-progress"); bar.classList.remove("hidden");
    try {
      const { url } = await upload("/chat/attachment", file, (p) => { bar.firstElementChild.style.width = Math.round(p * 100) + "%"; });
      groups.sendMessage(gid, input.value.trim(), { attachmentUrl: url, replyTo }); input.value = ""; replyTo = null; autosize(); paintCtx();
    } catch (err) { toast(err.message, "error"); }
    finally { uploading = false; bar.classList.add("hidden"); bar.firstElementChild.style.width = "0"; }
  });

  $("#back").addEventListener("click", () => navigate("/app"));
  $("#who").addEventListener("click", () => openGroupInfo(gid)); $("#who2").addEventListener("click", () => openGroupInfo(gid)); $("#info").addEventListener("click", () => openGroupInfo(gid));
  setTimeout(() => input.focus(), 50);
}
