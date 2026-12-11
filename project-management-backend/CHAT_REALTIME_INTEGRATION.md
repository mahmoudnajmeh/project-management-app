The backend tracks foreground conversations per authenticated STOMP session. A WebSocket connection, subscription, generic heartbeat, or conversation-history request alone does not establish that a conversation is being viewed.

Use the existing JWT-authenticated `/ws` SockJS connection and private subscriptions `/user/queue/messages`, `/user/queue/read`, and `/user/queue/notifications`.

Publish to `/app/chat.view` when a conversation opens, changes, closes, gains or loses focus, or changes document visibility:

```json
{"receiverId":123,"active":true}
```

`receiverId` is the other participant, not the current user. Set `active` to true only when the conversation is open, it is the selected conversation, `document.visibilityState === 'visible'`, and `document.hasFocus()` is true. The server derives the viewing user and session from authenticated STOMP headers; do not send a user or session identifier in the payload.

Publish `{"active":false}` immediately on close, unmount, blur, hidden visibility, or page exit. Switching directly to another visible conversation can publish its new `receiverId` with `active:true`. Renew the true state every 15 seconds only while these foreground conditions still hold. Generic `/app/heartbeat` and `/app/ping` do not renew it. Each state expires after 45 seconds if updates stop; disconnect removes it immediately. Resubscribe and publish the current state after reconnection. A lost close/background signal can leave the old state effective until its lease expires.

Opening or returning to a foreground conversation marks its incoming messages as read, clears matching persisted message notifications, and publishes these events after the transaction commits:

| Destination | Event | Required client behavior |
| --- | --- | --- |
| `/user/queue/notifications` | `CONVERSATION_READ`, with `senderId` equal to the peer, `receiverId` equal to the reader, and conversation `unreadCount:0` | Mark or remove only that peer's unread chat notifications in local state and clear its conversation badge across this user's sessions. Do not remove unrelated notifications or display a toast. |
| `/user/queue/notifications` | `UNREAD_COUNT`, with `count` | Replace the total chat unread count with `count`; never increment it for this control event. |
| `/user/queue/notifications` | `UNREAD_COUNT_UPDATE`, with `unreadCount`, when persisted message notifications changed | Replace the persisted notification unread count. This is separate from the chat message count and is not a new notification. |
| Sender's `/user/queue/read` | `READ_RECEIPT`, with `senderId` equal to the reader, `receiverId` equal to the original sender, and `read:true` | Mark outgoing messages to that reader as read; do not mark the reverse direction or other conversations. |

Incoming messages still arrive on `/user/queue/messages`. If a recipient session has a current foreground view for that sender, the message is persisted and delivered with `read:true`, a read receipt is sent, and no `NOTIFICATION` alert is generated. Otherwise the message remains unread, the server sends the existing `NOTIFICATION` event with message `id`, `senderId`, `senderName`, and `receiverId`, and broadcasts the authoritative unread count. One genuinely foreground session is sufficient; other tabs do not override or close that session's view.

The existing frontend requires these changes before the UI behavior is complete:

1. In `useChat.ts` and `ChatModal.tsx`, publish the view state above from the shared STOMP session and gate automatic read acknowledgments on the same foreground conditions. The current modal acknowledges every received message even while hidden. Keep `/app/chat.read` or `POST /api/chat/read/{currentUserId}/{peerId}` for explicit read acknowledgment; neither endpoint creates a long-lived foreground view.
2. In `Header.tsx`, stop unconditionally creating an unread notification from every message. Honor `message.read`; never create an unread alert or increment a badge when it is true. Use one chat alert source or deduplicate the message callback and `NOTIFICATION` callback by the server message ID and sender.
3. Handle the control events in the table before checks for notification content. They intentionally have no alert `content`. Apply `CONVERSATION_READ` to matching local chat notifications, including existing `MESSAGE` notifications. Do not use the conversation-specific zero to clear the global count when other conversations remain unread.
4. On reconnect or refresh, reconcile through the existing authenticated `/api/chat/unread/{currentUserId}`, `/api/chat/messages/unread/{currentUserId}`, and conversation endpoints. Stored messages retain their read state. A history fetch does not itself mark messages as read or suppress future notifications.

Persisted notification clearing is restricted to the reader, peer sender, unread state, and `entityType:"MESSAGE"`. Project, task, and other senders' notifications remain unchanged. HTTP read/count endpoints require the current user to own the requested read state; conversation history requires participation. Existing STOMP authentication, private queue authorization, and send/typing rate limits remain in place.

The session state follows the existing in-memory WebSocket broker architecture. It is not a shared presence registry for a multi-instance deployment.
