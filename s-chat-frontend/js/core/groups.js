// Group chat domain logic. Mirrors core/chats.js: views read `state.groups` / `state.groupMessages` and listen for bus events
// ("chats" for the list, "group:<id>" for a conversation, "group-typing:<id>", "group-details:<id>").
import { api } from "./api.js";
import { state, bus } from "./state.js";
import { send as wsSend } from "./ws.js";
import { uid } from "./util.js";
import { toast } from "./ui.js";

export const QUICK_REACTIONS = ["\u2764\uFE0F", "😂", "👍", "😮", "😢", "🙏"];
const pendingAcks = new Map(); // clientMessageId -> timeout
const emitList = () => bus.emit("chats");
const emitConv = (gid) => bus.emit("group:" + gid);
const byTime = (a, b) => Date.parse(a.sentAt) - Date.parse(b.sentAt);

export const groupById = (id) => state.groups.get(id);

// ------------------------------------------------------------------------------------ loading
export async function loadGroups() {
  const list = await api("/chat/groups");
  const next = new Map();
  for (const g of list) {
    const prev = state.groups.get(g.id);
    next.set(g.id, { ...g, unreadCount: state.activeGroupId === g.id ? 0 : g.unreadCount || 0, _prev: undefined });
    if (prev && prev.latestMessageAt && Date.parse(prev.latestMessageAt) > Date.parse(g.latestMessageAt || 0)) next.get(g.id).latestMessageAt = prev.latestMessageAt;
  }
  state.groups = next; emitList();
}

export async function loadDetails(gid) {
  const d = await api(`/chat/groups/${gid}`);
  state.groupDetails.set(gid, d);
  const g = state.groups.get(gid);
  if (g) { g.name = d.name; g.avatarUrl = d.avatarUrl; g.myRole = d.myRole; g.memberCount = d.members.length; emitList(); }
  bus.emit("group-details:" + gid);
  return d;
}

export async function loadHistory(gid, page = 0) {
  const rows = await api(`/chat/groups/${gid}/messages?page=${page}&size=50`);
  const have = state.groupMessages.get(gid) || [];
  const ids = new Set(have.map((m) => m.id));
  const merged = [...rows.filter((m) => !ids.has(m.id)), ...have].sort(byTime);
  state.groupMessages.set(gid, merged);
  state.groupHasMore.set(gid, rows.length === 50);
  emitConv(gid);
  return rows;
}

// ------------------------------------------------------------------------------------ sending
const me = () => state.me;
function touch(gid, m, { unread = false } = {}) {
  const g = state.groups.get(gid); if (!g) return;
  g.latestMessage = m.deleted ? "This message was deleted" : m.content; g.latestAttachmentUrl = m.attachmentUrl || null;
  g.latestMessageAt = m.sentAt; g.latestSenderId = m.senderId; g.latestSenderName = m.senderName;
  if (unread) g.unreadCount = (g.unreadCount || 0) + 1;
  emitList();
}

export function sendMessage(gid, text, { attachmentUrl = null, replyTo = null } = {}) {
  const cid = uid();
  const g = state.groups.get(gid);
  const m = {
    id: "pending-" + cid, groupId: gid, senderId: me().id, senderName: me().username, content: text, attachmentUrl,
    sentAt: new Date().toISOString(), deleted: false, editedAt: null, reactions: [], mentions: [], readByCount: 0,
    recipientCount: Math.max(0, (g?.memberCount || 1) - 1), clientMessageId: cid, _pending: true,
    replyTo: replyTo ? { messageId: replyTo.id, senderId: replyTo.senderId, senderName: replyTo.senderName, snippet: (replyTo.content || "").slice(0, 120), attachmentUrl: replyTo.attachmentUrl || null, deleted: !!replyTo.deleted } : null,
  };
  const list = state.groupMessages.get(gid) || []; list.push(m); state.groupMessages.set(gid, list);
  touch(gid, m); emitConv(gid);
  transmit(m);
  return m;
}

function transmit(m) {
  m._failed = false; m._pending = true;
  const ok = wsSend({ type: "group_chat", groupId: m.groupId, content: m.content, attachmentUrl: m.attachmentUrl, replyToMessageId: m.replyTo?.messageId || null, clientMessageId: m.clientMessageId });
  if (!ok) return fail(m, "Not connected. Reconnecting. Tap retry to send.");
  clearTimeout(pendingAcks.get(m.clientMessageId));
  pendingAcks.set(m.clientMessageId, setTimeout(() => fail(m, null), 12000));
}
function fail(m, text) {
  if (!m._pending) return;
  m._pending = false; m._failed = true;
  if (text) toast(text, "error");
  emitConv(m.groupId);
}
export function retry(m) { transmit(m); emitConv(m.groupId); }
export function discardFailed(m) {
  const list = state.groupMessages.get(m.groupId) || [];
  state.groupMessages.set(m.groupId, list.filter((x) => x !== m)); emitConv(m.groupId);
}

export async function editMessage(m, text) {
  const d = await api(`/chat/groups/${m.groupId}/messages/${m.id}`, { method: "PATCH", body: { content: text } });
  Object.assign(m, { content: d.content, editedAt: d.editedAt, mentions: d.mentions }); emitConv(m.groupId);
}
export async function deleteMessage(m) {
  const d = await api(`/chat/groups/${m.groupId}/messages/${m.id}`, { method: "DELETE" });
  Object.assign(m, { deleted: true, content: d.content, attachmentUrl: null, reactions: [] }); emitConv(m.groupId);
}
export async function react(m, emoji) {
  const mine = (m.reactions || []).find((r) => r.userId === me().id);
  const list = mine && mine.reactionType === emoji
    ? await api(`/chat/groups/${m.groupId}/messages/${m.id}/reactions`, { method: "DELETE" })
    : await api(`/chat/groups/${m.groupId}/messages/${m.id}/reactions`, { method: "POST", body: { reactionType: emoji } });
  m.reactions = list; emitConv(m.groupId);
}
export const readers = (gid, mid) => api(`/chat/groups/${gid}/messages/${mid}/readers`);

export function markRead(gid) {
  const g = state.groups.get(gid);
  if (!g || !g.unreadCount) return;
  g.unreadCount = 0; emitList();
  api(`/chat/groups/${gid}/read`, { method: "POST" }).catch(() => {});
}
export function notifyTyping(gid, isTyping) { wsSend({ type: "group_typing", groupId: gid, isTyping }); }

// ------------------------------------------------------------------------------------ group management
export async function createGroup(name, memberIds, avatarUrl) {
  const d = await api("/chat/groups", { method: "POST", body: { name, memberIds, avatarUrl: avatarUrl || null } });
  await loadGroups(); return d;
}
export async function updateGroup(gid, patch) { const d = await api(`/chat/groups/${gid}`, { method: "PATCH", body: patch }); state.groupDetails.set(gid, d); await loadGroups(); bus.emit("group-details:" + gid); return d; }
export const addMember = async (gid, userId) => { await api(`/chat/groups/${gid}/members`, { method: "POST", body: { userId } }); await loadDetails(gid); };
export const removeMember = async (gid, userId) => { await api(`/chat/groups/${gid}/members/${userId}`, { method: "DELETE" }); await loadDetails(gid); };
export const promote = async (gid, userId) => { await api(`/chat/groups/${gid}/members/${userId}/admin`, { method: "POST" }); await loadDetails(gid); };
export const demote = async (gid, userId) => { await api(`/chat/groups/${gid}/members/${userId}/admin`, { method: "DELETE" }); await loadDetails(gid); };
export const transferOwnership = async (gid, userId) => { await api(`/chat/groups/${gid}/ownership/${userId}`, { method: "POST" }); await loadDetails(gid); };
export async function leave(gid) { await api(`/chat/groups/${gid}/me`, { method: "DELETE" }); dropGroup(gid); }
function dropGroup(gid) {
  state.groups.delete(gid); state.groupMessages.delete(gid); state.groupDetails.delete(gid);
  if (state.activeGroupId === gid) { state.activeGroupId = null; bus.emit("group-gone", gid); }
  emitList();
}

// ------------------------------------------------------------------------------------ realtime frames
let readTimer = null;
export function handleFrame(f) {
  const gid = f.groupId, list = state.groupMessages.get(gid);
  switch (f.type) {
    case "group_ack": {
      clearTimeout(pendingAcks.get(f.clientMessageId)); pendingAcks.delete(f.clientMessageId);
      const l = state.groupMessages.get(gid); if (!l) break;
      const m = l.find((x) => x.clientMessageId === f.clientMessageId && x._pending !== undefined);
      if (m) { m.id = f.id; m._pending = false; m._failed = false; }
      emitConv(gid); break;
    }
    case "group_chat": {
      const incoming = { ...f, deleted: false, editedAt: null, reactions: [], readByCount: 0, recipientCount: 0, mentions: f.mentions || [],
        attachmentUrl: f.attachmentUrl || null, senderAvatarUrl: f.senderAvatarUrl || null, replyTo: f.replyTo ? { ...f.replyTo, snippet: f.replyTo.snippet || null, attachmentUrl: f.replyTo.attachmentUrl || null } : null };
      if (list && !list.some((x) => x.id === incoming.id)) { list.push(incoming); list.sort(byTime); }
      const viewing = state.activeGroupId === gid && document.visibilityState === "visible";
      touch(gid, incoming, { unread: !viewing });
      if (list) emitConv(gid);
      if (viewing) markRead(gid);
      if (!state.groups.has(gid)) loadGroups().catch(() => {});
      clearGroupTyping(gid, f.senderId);
      break;
    }
    case "group_message_edited": { const m = list?.find((x) => x.id === f.id); if (m) { Object.assign(m, { content: f.content, editedAt: f.editedAt, mentions: f.mentions || [] }); emitConv(gid); } const g = state.groups.get(gid); if (g && g.latestMessageAt && list && list[list.length - 1]?.id === f.id) { g.latestMessage = f.content; emitList(); } break; }
    case "group_message_deleted": { const m = list?.find((x) => x.id === f.id); if (m) { Object.assign(m, { deleted: true, content: "This message was deleted", attachmentUrl: null, reactions: [] }); emitConv(gid); } break; }
    case "group_reaction": { const m = list?.find((x) => x.id === f.messageId); if (m) { m.reactions = f.reactions || []; emitConv(gid); } break; }
    case "group_read": {
      if (state.activeGroupId !== gid) break;
      clearTimeout(readTimer); readTimer = setTimeout(() => refreshReadCounts(gid), 800); break;
    }
    case "group_typing": {
      if (f.from === me().id) break;
      const t = state.groupTyping.get(gid) || new Map(); state.groupTyping.set(gid, t);
      clearTimeout(t.get(f.from)?.timer);
      if (f.isTyping) t.set(f.from, { name: f.fromName, timer: setTimeout(() => clearGroupTyping(gid, f.from), 5000) });
      else t.delete(f.from);
      bus.emit("group-typing:" + gid); bus.emit("group-typing"); break;
    }
    case "group_member_removed": case "group_member_left":
      if (f.userId === me().id) { dropGroup(gid); toast(f.type === "group_member_removed" ? "You were removed from a group" : "You left the group"); break; }
      loadGroups().catch(() => {}); if (state.groupDetails.has(gid)) loadDetails(gid).catch(() => {}); break;
    default: // created / member added / admin changes / ownership / renamed
      loadGroups().catch(() => {}); if (state.groupDetails.has(gid)) loadDetails(gid).catch(() => {});
  }
}
function clearGroupTyping(gid, userId) { const t = state.groupTyping.get(gid); if (t?.has(userId)) { clearTimeout(t.get(userId).timer); t.delete(userId); bus.emit("group-typing:" + gid); bus.emit("group-typing"); } }

async function refreshReadCounts(gid) {
  try {
    const rows = await api(`/chat/groups/${gid}/messages?page=0&size=50`);
    const list = state.groupMessages.get(gid) || [];
    for (const r of rows) { const m = list.find((x) => x.id === r.id); if (m && m.senderId === me().id) { m.readByCount = r.readByCount; m.recipientCount = r.recipientCount; } }
    emitConv(gid);
  } catch { /* cosmetic */ }
}
