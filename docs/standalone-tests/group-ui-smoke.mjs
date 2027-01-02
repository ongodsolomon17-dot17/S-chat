import { JSDOM } from "jsdom";
const dom = new JSDOM('<!doctype html><html><body><div id="app"></div><div id="toasts"></div><div id="modal-root"></div></body></html>', { url: "https://app.test/app", pretendToBeVisual: true });
const w = dom.window;
for (const k of ["window","document","localStorage","sessionStorage","HTMLElement","Node","CustomEvent","Event","location","history","FormData","XMLHttpRequest","MouseEvent","KeyboardEvent"]) {
  Object.defineProperty(globalThis, k, { value: k === "window" ? w : k === "document" ? w.document : k in w ? w[k] : undefined, configurable: true, writable: true });
}
Object.defineProperty(globalThis, "navigator", { value: w.navigator, configurable: true });
const cssEscape = (s) => String(s).replace(/[^a-zA-Z0-9_-]/g, (c) => "\\" + c);
globalThis.CSS = w.CSS = { escape: cssEscape };
w.Element.prototype.scrollIntoView = () => {}; w.Element.prototype.animate = () => ({});
globalThis.getComputedStyle = w.getComputedStyle.bind(w); globalThis.requestAnimationFrame = (f) => setTimeout(f, 0);
w.matchMedia = globalThis.matchMedia = () => ({ matches: false, addEventListener() {}, removeEventListener() {}, addListener() {}, removeListener() {} });
globalThis.innerWidth = 1200; globalThis.innerHeight = 800;
w.S_CHAT_CONFIG = { API_BASE_URL: "https://api.test/api", WS_URL: "wss://api.test/ws", APP_NAME: "S-Chat", EDIT_WINDOW_MINUTES: 15 };

let pass = 0, fail = 0; const check = (n, c, extra = "") => { if (c) pass++; else { fail++; console.log("FAIL:", n, extra); } };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const errors = []; w.addEventListener("error", (e) => errors.push(e.message)); process.on("unhandledRejection", (e) => errors.push("unhandled: " + (e?.stack || e)));

// ----- fake server ---------------------------------------------------------------------------------
const ME = "u-alice", BOB = "u-bob", CAROL = "u-carol", G = "11111111-1111-1111-1111-111111111111";
const now = Date.now(), iso = (m) => new Date(now - m * 60000).toISOString();
const members = [
  { userId: ME, username: "alice", publicId: "a1", profilePictureUrl: null, role: "ADMIN", joinedAt: iso(500) },
  { userId: BOB, username: "bob", publicId: "b1", profilePictureUrl: null, role: "MEMBER", joinedAt: iso(500) },
  { userId: CAROL, username: "carol", publicId: "c1", profilePictureUrl: null, role: "MEMBER", joinedAt: iso(400) },
];
const details = { id: G, name: "Weekend plans", avatarUrl: null, createdBy: ME, createdAt: iso(500), myRole: "ADMIN", members };
const mk = (id, sender, name, content, mins, extra = {}) => ({ id, groupId: G, senderId: sender, senderName: name, senderAvatarUrl: null, content, attachmentUrl: null, sentAt: iso(mins), deleted: false, editedAt: null, replyTo: null, reactions: [], mentions: [], readByCount: 0, recipientCount: 2, clientMessageId: null, ...extra });
const history = [
  mk("m1", BOB, "bob", "Who is coming Saturday? @alice @carol", 30, { mentions: [ME, CAROL] }),
  mk("m2", ME, "alice", "I'm in <b>bold</b> & ready", 20, { readByCount: 2 }),
  mk("m3", CAROL, "carol", "Count me in", 10, { replyTo: { messageId: "m2", senderId: ME, senderName: "alice", snippet: "I'm in", attachmentUrl: null, deleted: false }, reactions: [{ userId: ME, reactionType: "👍" }, { userId: BOB, reactionType: "👍" }] }),
  mk("m4", ME, "alice", "Sending this", 2, { readByCount: 1 }),
];
const summary = { id: G, name: "Weekend plans", avatarUrl: null, createdBy: ME, createdAt: iso(500), myRole: "ADMIN", memberCount: 3, latestMessage: "Sending this", latestAttachmentUrl: null, latestMessageAt: iso(2), latestSenderId: ME, latestSenderName: "alice", unreadCount: 3 };
const calls = [];
globalThis.fetch = async (url, opts = {}) => {
  const u = new URL(url), path = u.pathname.replace(/^\/api/, ""), method = opts.method || "GET", body = opts.body ? JSON.parse(opts.body) : null;
  calls.push(method + " " + path + u.search + (body ? " " + JSON.stringify(body) : ""));
  const J = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { "content-type": "application/json" } });
  if (path === "/chat/groups" && method === "GET") return J([summary]);
  if (path === `/chat/groups/${G}` && method === "GET") return J(details);
  if (path === `/chat/groups/${G}/messages` && method === "GET") return J(history);
  if (path === `/chat/groups/${G}/read`) return new Response(null, { status: 204 });
  if (path.endsWith("/reactions") && method === "POST") return J([{ userId: ME, reactionType: body.reactionType }]);
  if (path.endsWith("/reactions") && method === "DELETE") return J([]);
  if (/\/messages\/m\d$/.test(path) && method === "PATCH") return J({ ...history[1], content: body.content, editedAt: new Date().toISOString() });
  if (/\/messages\/m\d$/.test(path) && method === "DELETE") return J({ ...history[1], deleted: true, content: "This message was deleted" });
  if (path.endsWith("/readers")) return J({ readBy: [{ userId: BOB, username: "bob", readAt: iso(1) }], notReadBy: [{ userId: CAROL, username: "carol", readAt: null }] });
  if (path === "/auth/ws-ticket") return J({ ticket: "t1" });
  if (path === "/chat/groups" && method === "POST") return J({ ...details, id: "22222222-2222-2222-2222-222222222222", name: body.name });
  return J({}, 404);
};
class FakeWS { static OPEN = 1; static CONNECTING = 0; static CLOSED = 3; constructor(u) { this.url = u; this.readyState = 0; this.sent = []; FakeWS.last = this; setTimeout(() => { this.readyState = 1; this.onopen?.(); }, 5); } send(d) { this.sent.push(JSON.parse(d)); } close() { this.readyState = 3; this.onclose?.(); } }
globalThis.WebSocket = w.WebSocket = FakeWS;

// ----- load the real app modules ------------------------------------------------------------------------------------
const base = "file:///home/claude/S-chat/s-chat-frontend/js/";
const { state, bus, totalUnread } = await import(base + "core/state.js");
const { Session } = await import(base + "core/api.js");
const groups = await import(base + "core/groups.js");
const wsmod = await import(base + "core/ws.js");
await import(base + "core/chats.js"); // registers the frame dispatcher
const shell = await import(base + "views/shell.js");
const { renderGroupConversation, leaveGroupConversation } = await import(base + "views/group-conversation.js");
const { openGroupInfo, openCreateGroup } = await import(base + "views/group-ui.js");
const chats = await import(base + "core/chats.js");
bus.on("ws:frame", (f) => chats.handleFrame(f)); // main.js does this in the real app

const payload = Buffer.from(JSON.stringify({ exp: Math.floor(Date.now() / 1000) + 3600 })).toString("base64url");
Session.set(`h.${payload}.s`);
state.me = { id: ME, username: "alice", role: "USER" };
state.chats.set(BOB, { user: { id: BOB, username: "bob", profilePictureUrl: null }, unreadCount: 0 });
state.chats.set(CAROL, { user: { id: CAROL, username: "carol", profilePictureUrl: null }, unreadCount: 0 });
const $ = (s, r = document) => r.querySelector(s), $$ = (s, r = document) => [...r.querySelectorAll(s)];

// 1) list ---------------------------------------------------------------------------------------------------------------
shell.renderShell("chats", { conv: true });
await groups.loadGroups(); await sleep(10);
let list = $("#list-pane");
check("group row appears in the chat list", !!$(".row[data-group]", list), list?.innerHTML.slice(0, 300));
check("row shows the group name and Group pill", list.textContent.includes("Weekend plans") && list.textContent.includes("Group"));
check("row shows latest message with 'You:'", list.textContent.includes("You: Sending this"));
check("unread badge shows 3", $(".row[data-group] .badge")?.textContent.trim() === "3");
check("total unread includes groups", totalUnread() === 3);

// 2) open the group -------------------------------------------------------------------------------------------------------
await renderGroupConversation(G); await sleep(60);
const msgs = $$("#msgs .msg");
check("4 messages rendered", msgs.length === 4, String(msgs.length));
check("header shows the group name", $("#g-name")?.textContent === "Weekend plans");
check("header shows member count", $("#status")?.textContent.includes("3 members"), $("#status")?.textContent);
check("incoming message shows the sender name", msgs[0].textContent.includes("bob"));
check("my message has no sender label", !msgs[1].querySelector(".small"));
check("@mention is highlighted", $$(".mention", msgs[0]).length === 2, msgs[0].innerHTML);
check("message HTML is escaped (no injected <b>)", !msgs[1].querySelector("b") && msgs[1].textContent.includes("<b>bold</b>"));
check("reply preview rendered ('You' for my own message)", !!msgs[2].querySelector(".reply-preview") && msgs[2].querySelector(".reply-preview").textContent.includes("You"));
check("reactions grouped: 👍 2 and mine", msgs[2].querySelector(".reaction.mine")?.textContent.includes("2"), msgs[2].innerHTML.slice(-300));
check("read by all -> blue ticks", !!msgs[1].querySelector(".tick.read"));
check("partly read -> plain double tick", !!msgs[3].querySelector(".tick") && !msgs[3].querySelector(".tick.read"));
check("mentioned-me message is highlighted", msgs[0].querySelector(".bubble")?.getAttribute("style")?.includes("box-shadow"));
check("opening the group marks it read", calls.some((c) => c === `POST /chat/groups/${G}/read`));
check("unread cleared locally", state.groups.get(G).unreadCount === 0);

// 3) live frames -----------------------------------------------------------------------------------------------------------
groups.handleFrame({ type: "group_chat", id: "m5", groupId: G, senderId: CAROL, senderName: "carol", senderAvatarUrl: "", content: "See you there @alice", attachmentUrl: "", sentAt: new Date().toISOString(), mentions: [ME] });
await sleep(10);
check("incoming live message appears", $$("#msgs .msg").length === 5);
check("viewing the group: stays read (no unread)", state.groups.get(G).unreadCount === 0);
check("duplicate frame is ignored", (groups.handleFrame({ type: "group_chat", id: "m5", groupId: G, senderId: CAROL, senderName: "carol", content: "dup", sentAt: new Date().toISOString(), mentions: [] }), $$("#msgs .msg").length === 5));
groups.handleFrame({ type: "group_typing", groupId: G, from: BOB, fromName: "bob", isTyping: true }); await sleep(5);
check("typing indicator in header", $("#status")?.textContent.includes("bob typing"), $("#status")?.textContent);
groups.handleFrame({ type: "group_typing", groupId: G, from: BOB, fromName: "bob", isTyping: false }); await sleep(5);
check("typing indicator clears", $("#status")?.textContent.includes("members"));
groups.handleFrame({ type: "group_message_edited", groupId: G, id: "m1", content: "Edited text", editedAt: new Date().toISOString(), mentions: [] }); await sleep(5);
check("live edit shows 'edited'", $$("#msgs .msg")[0].textContent.includes("Edited text") && $$("#msgs .msg")[0].textContent.includes("edited"));
groups.handleFrame({ type: "group_reaction", groupId: G, messageId: "m1", reactions: [{ userId: CAROL, reactionType: "❤️" }] }); await sleep(5);
check("live reaction appears", $$("#msgs .msg")[0].textContent.includes("❤️"));
groups.handleFrame({ type: "group_message_deleted", groupId: G, id: "m1", deletedBy: BOB }); await sleep(5);
check("live delete shows tombstone", $$("#msgs .msg")[0].textContent.includes("This message was deleted"));

// 4) sending over a (fake) WebSocket -------------------------------------------------------------------------------------------
await wsmod.connect(); await sleep(30);
check("websocket connected", state.wsConnected === true);
const input = $("#input"); input.value = "Hello @bob"; input.dispatchEvent(new w.Event("input"));
$("#send").click(); await sleep(10);
const sentFrame = FakeWS.last.sent.find((f) => f.type === "group_chat");
check("group_chat frame sent with clientMessageId", sentFrame && sentFrame.groupId === G && sentFrame.content === "Hello @bob" && /^[A-Za-z0-9_-]{8,64}$/.test(sentFrame.clientMessageId), JSON.stringify(sentFrame));
check("typing=false frame sent after sending", FakeWS.last.sent.some((f) => f.type === "group_typing" && f.isTyping === false));
check("pending message shows clock", $$("#msgs .msg").at(-1).querySelector(".tick")?.getAttribute("title") === "Sending");
bus.emit("ws:frame", { type: "group_ack", groupId: G, id: "m6", clientMessageId: sentFrame.clientMessageId }); await sleep(10);
check("ack turns it into a sent message", $$("#msgs .msg").at(-1).querySelector(".tick")?.getAttribute("title") === "Sent" && $$("#msgs .msg").at(-1).dataset.id === "m6");

// 5) failure + retry ------------------------------------------------------------------------------------------------------------------
FakeWS.last.close(); await sleep(5);
input.value = "offline one"; $("#send").click(); await sleep(10);
check("send while offline shows Retry", !!$("[data-retry]"), $("#msgs").innerHTML.slice(-300));

// 6) reply / edit / delete / info menu ---------------------------------------------------------------------------------------------------------
const row = $$("#msgs .msg").find((m) => m.dataset.id === "m4");
row.querySelector("[data-menu]").click(); await sleep(10);
const menu = $$("#ctx-menu [role=menuitem]").map((e) => e.textContent).join("|");
check("menu offers Reply / Edit / Message info / Delete for everyone", ["Reply", "Edit", "Message info", "Delete for everyone"].every((t) => menu.includes(t)), menu.slice(0, 300));
$$("#ctx-menu [role=menuitem]").find((b) => b.textContent.includes("Reply"))?.click(); await sleep(5);
check("reply bar appears", $("#ctx")?.textContent.includes("Replying to"));
$("#ctx-x")?.click();

// 7) @mention picker --------------------------------------------------------------------------------------------------------------------------------
input.value = "hi @bo"; input.setSelectionRange(6, 6); input.dispatchEvent(new w.Event("input")); await sleep(5);
check("mention picker suggests bob", !$("#mention-pop").classList.contains("hidden") && $("#mention-pop").textContent.includes("bob"));
$("#mention-pop [data-mention]")?.click(); await sleep(5);
check("picking inserts @bob ", input.value === "hi @bob ", JSON.stringify(input.value));

// 8) dialogs --------------------------------------------------------------------------------------------------------------------------------------------------------
await openGroupInfo(G); await sleep(20);
const modal = document.body.textContent;
check("group info lists members and Add members", modal.includes("carol") && modal.includes("Add members") && modal.includes("Leave group"));
check("owner's leave button is disabled", $("#gi-leave")?.disabled === true);
check("creator badge shown", modal.includes("Creator"));
$$("[data-close]").forEach((b) => b.click());
openCreateGroup(); await sleep(10);
check("create group lists friends", document.body.textContent.includes("bob") && document.body.textContent.includes("Create group"));


// ---- 9) reactions, edit, delete, message info, load more -----------------------------------------------------------
await renderGroupConversation(G); await sleep(60);   // fresh open (resets composer state)
let before = calls.length;
$$("#msgs .msg").find((m) => m.dataset.id === "m3").dispatchEvent(new w.MouseEvent("dblclick", { bubbles: true })); await sleep(20);
check("double-tap reacts with ❤️ (POST)", calls.slice(before).some((c) => c.includes("POST") && c.includes("/m3/reactions") && c.includes("❤️")), calls.slice(before).join(" | "));
before = calls.length;
$$("#msgs .msg").find((m) => m.dataset.id === "m4").querySelector("[data-menu]").click(); await sleep(10);
$$("#ctx-menu [data-q]").find((b) => b.dataset.q === "🙏")?.click(); await sleep(20);
check("quick reaction from the menu works", calls.slice(before).some((c) => c.includes("/m4/reactions") && c.includes("🙏")));
// edit
$$("#msgs .msg").find((m) => m.dataset.id === "m4").querySelector("[data-menu]").click(); await sleep(10);
$$("#ctx-menu [role=menuitem]").find((b) => b.textContent.includes("Edit"))?.click(); await sleep(5);
check("edit mode fills the composer", $("#input").value === "Sending this" && $("#ctx").textContent.includes("Editing message"));
before = calls.length; $("#input").value = "Sent (fixed)"; $("#send").click(); await sleep(20);
check("edit sends PATCH", calls.slice(before).some((c) => c.startsWith("PATCH") && c.includes("/messages/m4") && c.includes("Sent (fixed)")));
check("edited text + 'edited' label shown", $$("#msgs .msg").find((m) => m.dataset.id === "m4")?.textContent.includes("Sent (fixed)"));
// message info
$$("#msgs .msg").find((m) => m.dataset.id === "m4").querySelector("[data-menu]").click(); await sleep(10);
$$("#ctx-menu [role=menuitem]").find((b) => b.textContent.includes("Message info"))?.click(); await sleep(30);
check("message info shows read / not read", document.body.textContent.includes("Read by (1)") && document.body.textContent.includes("Not read yet (1)"));
$$("[data-close]").forEach((b) => b.click()); await sleep(5);
// delete (admin can also delete others' messages)
$$("#msgs .msg").find((m) => m.dataset.id === "m3").querySelector("[data-menu]").click(); await sleep(10);
const delItem = $$("#ctx-menu [role=menuitem]").find((b) => b.textContent.includes("Delete"));
check("admin sees delete on someone else's message", !!delItem && delItem.textContent.includes("admin"), delItem?.textContent);
delItem?.click(); await sleep(15);
before = calls.length; $$("button").find((b) => b.textContent.trim() === "Delete")?.click(); await sleep(30);
check("confirming delete sends DELETE", calls.slice(before).some((c) => c.startsWith("DELETE") && c.includes("/messages/m3")));
check("deleted message becomes a tombstone", $$("#msgs .msg").find((m) => m.dataset.id === "m3")?.textContent.includes("This message was deleted"));
// load more
state.groupHasMore.set(G, true); bus.emit("group:" + G); await sleep(10);
before = calls.length; $("#load-more")?.click(); await sleep(30);
check("load earlier messages requests page 1", calls.slice(before).some((c) => c.includes("page=1")));

// ---- 10) group settings & member management ------------------------------------------------------------------------------------------
await openGroupInfo(G); await sleep(30);
before = calls.length; $("#gi-name").value = "Renamed group"; $("#gi-save").click(); await sleep(30);
check("rename sends PATCH", calls.slice(before).some((c) => c.startsWith("PATCH /chat/groups/" + G) && c.includes("Renamed group")));
check("admin tools visible (photo + add members)", !!$("#gi-photo") && !!$("#gi-add"));
$$('[data-member]').find((b) => b.getAttribute("aria-label").includes("bob"))?.click(); await sleep(10);
const mm = $$("#ctx-menu [role=menuitem]").map((b) => b.textContent);
check("member menu offers Make admin / Make group owner / Remove", ["Make admin", "Make group owner", "Remove from group"].every((t) => mm.some((x) => x.includes(t))), mm.join("|"));
before = calls.length; $$("#ctx-menu [role=menuitem]").find((b) => b.textContent.includes("Make admin"))?.click(); await sleep(30);
check("Make admin sends POST .../admin", calls.slice(before).some((c) => c.startsWith("POST") && c.includes("/members/" + BOB + "/admin")));
$$("[data-close]").forEach((b) => b.click()); await sleep(5);

// ---- 11) removed from the group -> it disappears and the screen leaves ---------------------------------------------------------------
groups.handleFrame({ type: "group_member_removed", groupId: G, userId: ME }); await sleep(20);
check("removed group disappears from the list", state.groups.size === 0 && !$(".row[data-group]"));
check("no messages kept for a group you left", !state.groupMessages.has(G));

// ---- 12) create a group ----------------------------------------------------------------------------------------------------------------------------
await groups.loadGroups(); openCreateGroup(); await sleep(10);
$("#cg-name").value = "Study group"; $$("#cg-friends input").find((i) => i.value === CAROL).checked = true;
before = calls.length; $("#cg-go").click(); await sleep(40);
const created = calls.slice(before).find((c) => c.startsWith("POST /chat/groups "));
check("create group posts name + selected friends", created && created.includes("Study group") && created.includes(CAROL) && !created.includes(BOB), created);
check("creator navigates to the new group", location.pathname.startsWith("/app/g/22222222"), location.pathname);

leaveGroupConversation();
check("no uncaught errors during the whole run", errors.length === 0, errors.join("\n"));
console.log(`passed=${pass} failed=${fail}`);
process.exit(fail ? 1 : 0);
