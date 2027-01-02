// Dialogs for groups: create, group info & member management, and "message info" (who read it).
import { html, raw, $, $$, esc, avatar } from "../core/util.js";
import { state, bus } from "../core/state.js";
import { openModal, openMenu, confirmDialog, toast } from "../core/ui.js";
import { upload } from "../core/api.js";
import { navigate } from "../router.js";
import * as groups from "../core/groups.js";
import { AI_ID } from "../core/chats.js";

const SYSTEM_USER = "schat.verify";
const MAX_MEMBERS = 50;
const groupAvatar = (g, size) => avatar({ username: g.name || "Group", profilePictureUrl: g.avatarUrl || null }, size);
export { groupAvatar };

/** Friends you can put in a group (not the AI assistant, not the verification sender). */
const friendList = () => [...state.chats.entries()].filter(([id, c]) => id !== AI_ID && !c.ai && c.user.username !== SYSTEM_USER).map(([, c]) => c.user)
  .sort((a, b) => a.username.localeCompare(b.username));

function friendPicker(users, selected, listId) {
  if (!users.length) return html`<p class="small muted">You have no friends to add yet.</p>`;
  return html`<div id="${listId}" style="max-height:240px;overflow:auto">${users.map((u) => html`<label class="row" style="cursor:pointer;gap:10px;align-items:center">
    <input type="checkbox" value="${u.id}" ${selected.has(u.id) ? raw("checked") : ""} style="width:auto">${avatar(u, 36)}<span class="name">${u.username}</span></label>`)}</div>`;
}
const picked = (root, listId) => $$(`#${listId} input:checked`, root).map((i) => i.value);

// ---------------------------------------------------------------------------------- create
export function openCreateGroup() {
  const users = friendList();
  const m = openModal({
    title: "New group",
    body: html`<div id="cg-alert"></div>
      <div class="field"><label for="cg-name">Group name</label><input class="input" id="cg-name" maxlength="80" placeholder="e.g. Weekend plans" autocomplete="off"></div>
      <div class="field"><label>Add friends <span class="muted small">(up to ${MAX_MEMBERS - 1})</span></label>${friendPicker(users, new Set(), "cg-friends")}</div>`,
    footer: html`<button class="btn secondary" data-close>Cancel</button><button class="btn" id="cg-go">Create group</button>`,
  });
  setTimeout(() => $("#cg-name", m.el)?.focus(), 50);
  $("#cg-go", m.el).addEventListener("click", async (e) => {
    const b = e.currentTarget, name = $("#cg-name", m.el).value.trim();
    const alertBox = $("#cg-alert", m.el);
    if (!name) return (alertBox.innerHTML = '<div class="alert error">Give the group a name.</div>');
    b.disabled = true;
    try { const d = await groups.createGroup(name, picked(m.el, "cg-friends")); m.close(); navigate(`/app/g/${d.id}`); }
    catch (err) { alertBox.innerHTML = `<div class="alert error">${esc(err.message)}</div>`; b.disabled = false; }
  });
}

// ---------------------------------------------------------------------------------- group info
export async function openGroupInfo(gid) {
  let d;
  try { d = await groups.loadDetails(gid); } catch (e) { return toast(e.message, "error"); }
  const m = openModal({ title: "Group info", body: html`<div id="gi-body"></div>`, footer: html`<button class="btn secondary" data-close>Close</button>` });
  const paint = () => {
    d = state.groupDetails.get(gid) || d;
    const me = state.me.id, admin = d.myRole === "ADMIN", amOwner = d.createdBy === me;
    const rows = d.members.map((x) => html`<div class="row" style="cursor:default;gap:10px;align-items:center;padding-left:0;padding-right:0">
      ${avatar({ username: x.username, profilePictureUrl: x.profilePictureUrl }, 38)}
      <div class="meta"><div class="name">${x.username}${x.userId === me ? " (you)" : ""}</div></div>
      ${x.userId === d.createdBy ? html`<span class="pill">Creator</span>` : x.role === "ADMIN" ? html`<span class="pill">Admin</span>` : ""}
      ${admin && x.userId !== me && x.userId !== d.createdBy || (amOwner && x.userId !== me) ? html`<button class="icon-btn" data-member="${x.userId}" aria-label="Manage ${x.username}">⋯</button>` : ""}</div>`);
    $("#gi-body", m.el).innerHTML = html`
      <div class="center" style="margin-bottom:12px">${groupAvatar(d, 88)}<h3 style="margin:10px 0 2px">${d.name}</h3><p class="muted small">${d.members.length} member${d.members.length === 1 ? "" : "s"}</p></div>
      ${admin ? html`<div class="field"><label for="gi-name">Group name</label><div style="display:flex;gap:8px"><input class="input" id="gi-name" maxlength="80" value="${d.name}"><button class="btn secondary" id="gi-save">Save</button></div>
        <div style="margin-top:8px"><button class="btn secondary sm" id="gi-photo">Change group photo</button> ${d.avatarUrl ? html`<button class="btn ghost sm" id="gi-photo-rm">Remove photo</button>` : ""}<input type="file" id="gi-file" accept="image/*" class="hidden"></div></div>` : ""}
      <div style="display:flex;justify-content:space-between;align-items:center;margin:14px 0 4px"><b>Members</b>${admin && d.members.length < MAX_MEMBERS ? html`<button class="btn secondary sm" id="gi-add">Add members</button>` : ""}</div>
      <div>${rows}</div>
      <div style="margin-top:16px"><button class="btn secondary danger-text" id="gi-leave" ${amOwner ? raw("disabled title=\"Transfer ownership before leaving\"") : ""}>Leave group</button>
      ${amOwner ? html`<p class="small muted" style="margin-top:6px">You created this group. Make someone else the owner (⋯ next to their name) before you can leave.</p>` : ""}</div>`.s;
    wire();
  };
  const run = async (fn, ok) => { try { await fn(); if (ok) toast(ok, "success"); paint(); } catch (e) { toast(e.message, "error"); } };
  function wire() {
    const root = m.el;
    $("#gi-save", root)?.addEventListener("click", () => { const name = $("#gi-name", root).value.trim(); if (name) run(() => groups.updateGroup(gid, { name }), "Group renamed"); });
    $("#gi-photo", root)?.addEventListener("click", () => $("#gi-file", root).click());
    $("#gi-file", root)?.addEventListener("change", async (e) => {
      const f = e.target.files[0]; e.target.value = ""; if (!f) return;
      if (!f.type.startsWith("image/")) return toast("Choose an image file.", "error");
      run(async () => { const { url } = await upload("/chat/attachment", f); await groups.updateGroup(gid, { avatarUrl: url }); }, "Group photo updated");
    });
    $("#gi-photo-rm", root)?.addEventListener("click", () => run(() => groups.updateGroup(gid, { avatarUrl: "" }), "Photo removed"));
    $("#gi-add", root)?.addEventListener("click", () => openAddMembers(gid, d, () => paint()));
    $("#gi-leave", root)?.addEventListener("click", async () => {
      if (!(await confirmDialog({ title: "Leave this group?", message: "You'll stop receiving its messages.", confirmText: "Leave", danger: true }))) return;
      try { await groups.leave(gid); m.close(); navigate("/app"); } catch (e) { toast(e.message, "error"); }
    });
    $$("[data-member]", root).forEach((b) => b.addEventListener("click", () => {
      const x = d.members.find((y) => y.userId === b.dataset.member); if (!x) return;
      const amOwner = d.createdBy === state.me.id, items = [];
      if (x.role === "ADMIN") { if (amOwner || x.userId !== d.createdBy) items.push({ label: "Remove as admin", icon: "users", onClick: () => run(() => groups.demote(gid, x.userId), "Admin removed") }); }
      else items.push({ label: "Make admin", icon: "users", onClick: () => run(() => groups.promote(gid, x.userId), `${x.username} is now an admin`) });
      if (amOwner) items.push({ label: "Make group owner", icon: "shield", onClick: async () => { if (await confirmDialog({ title: `Make ${x.username} the owner?`, message: "They'll be able to remove you or delete the group's settings. This can't be undone by you.", confirmText: "Transfer", danger: true })) run(() => groups.transferOwnership(gid, x.userId), "Ownership transferred"); } });
      items.push({ label: "Remove from group", icon: "trash", danger: true, onClick: async () => { if (await confirmDialog({ title: `Remove ${x.username}?`, message: "They'll no longer see new messages in this group.", confirmText: "Remove", danger: true })) run(() => groups.removeMember(gid, x.userId), "Member removed"); } });
      openMenu(b, items);
    }));
  }
  paint();
  const off = bus.on("group-details:" + gid, () => { if (m.el.isConnected) paint(); else off(); });
}

function openAddMembers(gid, d, done) {
  const have = new Set(d.members.map((x) => x.userId));
  const users = friendList().filter((u) => !have.has(u.id));
  const m = openModal({
    title: "Add members",
    body: html`<div id="am-alert"></div>${users.length ? friendPicker(users, new Set(), "am-friends") : html`<p class="small muted">All your friends are already in this group.</p>`}`,
    footer: html`<button class="btn secondary" data-close>Cancel</button>${users.length ? html`<button class="btn" id="am-go">Add</button>` : ""}`,
  });
  $("#am-go", m.el)?.addEventListener("click", async (e) => {
    const ids = picked(m.el, "am-friends"); if (!ids.length) return;
    e.currentTarget.disabled = true;
    try { for (const id of ids) await groups.addMember(gid, id); toast("Members added", "success"); m.close(); done(); }
    catch (err) { $("#am-alert", m.el).innerHTML = `<div class="alert error">${esc(err.message)}</div>`; e.currentTarget.disabled = false; }
  });
}

// ---------------------------------------------------------------------------------- message info
export async function openMessageInfo(gid, msg) {
  let r;
  try { r = await groups.readers(gid, msg.id); } catch (e) { return toast(e.message, "error"); }
  const time = (iso) => (iso ? new Date(iso).toLocaleString([], { dateStyle: "medium", timeStyle: "short" }) : "");
  const list = (arr, withTime) => arr.length ? arr.map((x) => html`<div class="row" style="cursor:default;padding-left:0;padding-right:0"><div class="meta"><div class="name">${x.username}</div></div>${withTime ? html`<span class="small muted">${time(x.readAt)}</span>` : ""}</div>`) : html`<p class="small muted">Nobody yet.</p>`;
  openModal({
    title: "Message info",
    body: html`<p class="small muted">Sent ${time(msg.sentAt)}</p><h4 style="margin:12px 0 4px">Read by (${r.readBy.length})</h4>${list(r.readBy, true)}<h4 style="margin:12px 0 4px">Not read yet (${r.notReadBy.length})</h4>${list(r.notReadBy, false)}`,
    footer: html`<button class="btn secondary" data-close>Close</button>`,
  });
}
