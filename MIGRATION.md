# Chat Migration Guide — MongooseIM/XMPP → REST + WebSocket

Reference for client developers migrating off the MongooseIM (XMPP) chat backend.

This document maps **operations**: what you used to do over XMPP, and what you call instead.
It deliberately does not document request bodies, query parameters or response schemas — read those from the specs:

| Spec | Path | Covers |
|---|---|---|
| REST (OpenAPI 3) | `carbonio-ws-collaboration-openapi/src/main/resources/api.yaml` | Every REST operation. The JAX-RS interfaces are generated from this file, so it is always in sync with the routes. |
| WebSocket (AsyncAPI) | `carbonio-ws-collaboration-openapi/src/main/resources/asyncapi.yaml` | All WebSocket events — both the `DomainEvent` hierarchy (Room, Meeting, connection events) and the `WsEvent` hierarchy (chat, typing, presence). Java server stubs are generated from this file. |

## Which backend am I talking to?

Send `X-WSC-API-VERSION: 2.0.0` on every REST request and read the `X-WSC-API-VERSION` response header:

- **`2xx` with a JSON body:** the header echoes the version you sent (`2.0.0`): this is the REST/WebSocket
  backend described here. `2xx` responses without a JSON body (e.g. `204`) carry no header.
- **`422` with a version lower than `2.0.0` in the header** (e.g. `1.6.16`): a legacy MongooseIM-era backend
  that does not know `2.0.0`. The client cannot work with it: show a "server too old" state.
- **`422` with `2.0.0` in the header:** a 2.0.0 backend that does not support the version you sent (§10).
- **`2xx` with a JSON body and no `X-WSC-API-VERSION` header:** a legacy backend older than API versioning (it
  ignores the header). Treat it like the previous case: "server too old".

Every non-`2xx` REST response carries the server's own version in the header (a rejected WebSocket handshake does not). Requests without the header are not
version-checked (internal service-to-service callers rely on this); clients must always send it.

Practical consequences of the new architecture:

- **All writes are REST.** The HTTP response is the acknowledgement — there is no WebSocket ack event.
- **The WebSocket is push-only for chat**, except typing (§3).
- **One socket, not two.** The legacy setup needed a second connection to MongooseIM
  at `/services/messaging/ws-xmpp`; WSC never served that path, and it is no longer served once
  `carbonio-message-dispatcher` is stopped (§10, step 2).
- **Message ids are generated server-side.** Correlate optimistic placeholders with the `tempId`
  you send, not with a client-generated id.

---

## 1. XMPP → REST

| Old operation (XMPP) | XMPP mechanism | New operation (REST) |
|---|---|---|
| Send message | `message/groupchat` + `<markable>` | `POST /rooms/{roomId}/messages` |
| Send reply | + `<reply>` (`urn:xmpp:reply:0`) | `POST /rooms/{roomId}/messages` (`replyToId`) |
| Edit message | Fastening (`urn:xmpp:fasten:0`) + `<edit>` (`zextras:xmpp:edit:0`) | `PUT /rooms/{roomId}/messages/{messageId}/edit` |
| Delete message | Fastening + `<retract>` (`urn:esl:message-retract-by-stanza-id:0`) | `DELETE /rooms/{roomId}/messages/{messageId}` |
| Add or replace reaction | Fastening + `<reaction>` (`zextras:xmpp:reaction:0`) | `PUT /rooms/{roomId}/messages/{messageId}/reaction` (body `{reaction}`) |
| Remove reaction | same, empty `<body>` | `DELETE /rooms/{roomId}/messages/{messageId}/reaction` |
| Forward message | MAM fetch of the source stanza, then `POST /rooms/{roomId}/forward` | `POST /rooms/{roomId}/forward` — server-side, no client fetch |
| Load history | MAM (`urn:xmpp:mam:2`) + RSM paging | `GET /rooms/{roomId}/timeline` |
| Jump to a message | MAM `to-id` / date-bounded queries | `GET /rooms/{roomId}/timeline` (`around`) |
| Full-text search | MAM + `full-text-search` field | `GET /rooms/{roomId}/messages/search` |
| Export full history | MAM open-ended `start` | `GET /rooms/{roomId}/messages/export` |
| Mark as read | `<displayed>` (`urn:xmpp:chat-markers:0`) | `PUT /rooms/{roomId}/read` |
| Read markers of a room | IQ `esl:xmpp:smart-markers:0` | *no dedicated call needed* — see §2 |
| Pin message | IQ `urn:xmpp:pin:0` | `PUT /rooms/{roomId}/messages/{messageId}/pin` |
| Unpin message | IQ `zextras:iq:pin` + `action="delete"` | `DELETE /rooms/{roomId}/messages/{messageId}/pin` |
| Get pinned messages | IQ `zextras:iq:pin` | `GET /rooms/{roomId}/pin` |
| Load inbox | IQ `erlang-solutions.com:xmpp:inbox:0` | `GET /inbox` |
| Last activity of a user | IQ `jabber:iq:last`, one call per JID | `POST /presence/batch`, one call for N users |

Notes:

- **Pin used two namespaces in the legacy backend** (`urn:xmpp:pin:0` to create,
  `zextras:iq:pin` to read/delete). That inconsistency is gone — one REST resource.
- **One pin per room.** `PUT .../messages/{messageId}/pin` replaces the current pin: it writes one
  `MESSAGE_PINNED` row and sends only `MessagePinned` (no `MessageUnpinned` for the replaced message).
  `GET /rooms/{roomId}/pin` returns an array of 0 or 1 items. `DELETE .../pin` on a message that is not the
  current pin answers `204` and does nothing (no row, no event). Pinning a message that is deleted or not in the
  room answers `404`. Deleting the pinned message unpins it: the server
  writes `MESSAGE_UNPINNED` (author = the deleter) and sends `MessageUnpinned` right after `MessageDeleted`.
- **One reaction per user per message.** `PUT .../reaction` with body `{reaction}` creates your reaction or
  replaces the previous one, and sends exactly one `ReactionChanged`: `added` (you had none) or `updated` (you
  replaced a different emoji; `previousReaction` carries the old one). The same emoji again is a no-op: no
  write, no event. `DELETE .../reaction` removes your reaction whatever emoji it is and sends `removed`;
  without a reaction it answers `204` and sends nothing. Both answer `403` to a non-member and `404` when the
  message is not in the path room; `PUT` also answers `404` for a deleted message. `reaction` is 1 to 32 UTF-16
  code units; blank answers `400`.
- `GET /rooms/{roomId}/messages` (the cursor history of earlier 2.0.0 builds) is removed: use
  `GET /rooms/{roomId}/timeline`, which returns messages and system events in one discriminated list, supports
  `before`/`after`/`around` anchoring, and includes read markers.
- Both `POST /rooms/{roomId}/forward` (multi-target) and
  `POST /rooms/{roomId}/messages/{messageId}/forward` (single) exist. The former is the one in general use.

### Retrying a send: idempotency on `tempId`

`POST /rooms/{roomId}/messages` and `POST /rooms/{roomId}/attachments` are idempotent on `tempId`
(at most 64 characters) for **1 hour**, per room and sender. The two operations share the same
`tempId` space.

- The first request with a `tempId` creates the message as usual.
- A later request of the same sender in the same room with the same `tempId` creates nothing: no new
  message, no `MessageReceived`, no push notification and, for an upload, no stored file. It answers
  `201` with the message created by the first request, in its current state (edited text,
  `deletedInfo` if it was deleted meanwhile).
- While the first request is still running (an upload whose file is being stored), the retry answers
  `409`: wait for the `MessageReceived` carrying your `tempId`, or retry later. If the server stops
  during an upload or the claim release fails, retries with the same `tempId` answer `409` until the
  claim expires after 1 hour; the client should then send with a new `tempId`.
- A failed upload frees its `tempId`, so retrying it after an error creates the message.
- After 1 hour the same `tempId` creates a new message.

Requests without `tempId` are never deduplicated. Send a fresh `tempId` for every message and reuse it
only to retry that message.

## 2. Data that used to need its own request

Two things that were separate XMPP round-trips now arrive inside responses you already make:

- **Read markers** ride on `GET /rooms/{roomId}/timeline` (`markers`) and on each `GET /inbox` entry (`markers`).
  `GET /rooms/{roomId}/read` exists if you need them standalone. The markers of other users are clamped to
  your own `clearedAt` (§8); the schema is unchanged.
- **Member presence** rides on each `GET /inbox` entry (`room.members[].online` / `.lastActivity`).
  `POST /presence/batch` exists for arbitrary user sets.

## 3. Operations that stay on WebSocket

Not everything became REST. Ephemeral, high-frequency signals stay on the socket.

| Operation | Old (XMPP) | New (WebSocket) | Direction |
|---|---|---|---|
| Typing started | `<composing>` chatstate | action `Typing`, `status: "started"` | client → server |
| Typing stopped | `<paused>` chatstate | action `Typing`, `status: "stopped"` | client → server |
| Typing notification | `<composing>` stanza | event `Typing` | server → client |
| Presence announce | `<presence/>` stanza | *implicit* — opening the socket announces you | client → server |
| Presence offline | `<presence type="unavailable"/>` | *implicit* — closing your last socket (no grace period) | client → server |
| Presence notification | `<presence>` stanza | event `PresenceChanged` | server → client |
| Keepalive | IQ `urn:xmpp:ping` | action `ping` → event `Pong`, plus native WS ping/pong frames | bidirectional |

**Presence is asymmetric — worth knowing:**

- There is **no outbound presence action**. You never subscribe or announce; the socket lifecycle does it.
- Initial state comes from REST (`GET /inbox`, or `POST /presence/batch`, at most 100 user ids per request).
- Live changes come from the `PresenceChanged` event. Events, `/presence/batch` and `/inbox` all carry `online` and `lastActivity` (last time the user went offline, also while online); the client decides to show `lastActivity` only when offline. An ONLINE event reads `lastActivity` in the same transaction as the transition, so the pair `(lastActivity, online)` orders a user's presence states and a client can drop an event or snapshot older than the one it holds.
- Transition events are best-effort: on every `WebsocketConnected` (first connect and reconnects) reload presence from REST; it is sent only once the socket is subscribed, so nothing published after it is missed.

Typing, by contrast, is WebSocket in both directions.

## 4. WebSocket events (server → client)

### Connection and session model

- **Endpoint:** `ws://<host>/events`
- **Sub-protocol negotiation:** declare the application version as the requested sub-protocol
  (e.g. `Sec-WebSocket-Protocol: 2.0.0`). Clients that omit it are treated as version `1.6.0`
  and receive downgraded event names (`WebsocketConnected` → `websocketConnected`;
  Room/Meeting events to `SCREAMING_SNAKE_CASE`) — always declare your version. A handshake that
  offers only unsupported versions is rejected with `400`.
- **Authentication:** the HTTP session must be authenticated before the WebSocket handshake;
  unauthenticated connections are rejected.
- **Keep-alive:** the server sends a native WebSocket PING frame every 15 seconds and closes a
  session that leaves 3 PINGs in a row unanswered; standard libraries answer with PONG automatically.

On connect the server sends `WebsocketConnected` as soon as the socket is subscribed to events,
carrying the `queueId` the client must pass as the `queue-id` HTTP header in all meeting REST calls.

### Common envelope

Every event is a JSON object with at least:

| Field | Type | Description |
|---|---|---|
| `type` | string | Event discriminator (PascalCase, unless the client did not declare a sub-protocol version — see above). |

**Exact payload schemas are defined in and generated from
`carbonio-ws-collaboration-openapi/src/main/resources/asyncapi.yaml`** — that file is the single
source of truth for both the `DomainEvent` and `WsEvent` hierarchies. Do not rely on schema copies elsewhere.

### Per-event catalog

**Connection events** (direct WebSocket, no message broker):

| Event | Emitted when | Audience |
|---|---|---|
| `WebsocketConnected` | Connection is established and subscribed to events | The connecting client only |
| `MessageBrokerDisconnected` | Meeting media becomes unavailable: the server loses its RabbitMQ connection, or no video server heartbeat arrives for 60 seconds. Also sent right after `WebsocketConnected` when a client connects while media is unavailable. `startMeeting`, `joinMeeting`, `updateMediaStream`, `updateAudioStream` and `updateHandStatus` answer `424` while this persists | All connected clients; on connect, the connecting client only |
| `MessageBrokerRestored` | Meeting media is available again: the RabbitMQ connection is up and a video server heartbeat arrived within 60 seconds; those meeting calls stop answering `424` | All connected clients |
| `Pong` | Client sends a legacy `ping` message (prefer native WS PING frames) | The requesting client only |

**Room events** (published once to the message broker, which hands them to every WSC instance; each instance sends them to the open sessions of the recipients):

| Event | Emitted when | Audience |
|---|---|---|
| `RoomCreated` | A new room is created | All room members |
| `RoomNameChanged` | Room name changes | All room members |
| `RoomDescriptionChanged` | Room description changes | All room members |
| `RoomDeleted` | Room is deleted | All room members |
| `RoomMemberAdded` | A user is added to a room | All room members |
| `RoomMemberRemoved` | A user is removed from a room | All room members |
| `RoomOwnerPromoted` | A member gains owner rights | All room members |
| `RoomOwnerDemoted` | A member loses owner rights | All room members |
| `RoomMuted` | A member mutes room notifications | The member who muted |
| `RoomUnmuted` | A member unmutes room notifications | The member who unmuted |
| `RoomHistoryCleared` | `PUT /rooms/{roomId}/clear`: a member clears their own history (GROUP, ONE_TO_ONE), or an owner purges a TEMPORARY room | Per-user clear: only the clearing user (all their sessions). TEMPORARY purge: all room members |
| `RoomPictureChanged` | Room avatar is updated (use `updatedAt` to invalidate caches) | All room members |
| `RoomPictureDeleted` | Room avatar is removed | All room members |

**Meeting events** (delivered like room events, through the message broker to every WSC instance):

| Event | Emitted when | Audience |
|---|---|---|
| `MeetingCreated` | A meeting is created for a room | All room members |
| `MeetingDeleted` | A meeting is deleted | All room members |
| `MeetingStarted` | The first participant joins (meeting goes live) | All room members |
| `MeetingStopped` | The last participant leaves (meeting ends) | All meeting participants |
| `MeetingDeclined` | A user declines the meeting invitation | All meeting participants and the decliner (so the decliner's other devices stop ringing); in ONE_TO_ONE rooms, where it writes the `MEETING_DECLINED` line, all room members too |
| `MeetingParticipantJoined` | A participant joins the active meeting | All meeting participants |
| `MeetingParticipantLeft` | A participant leaves the active meeting, or a moderator kicks them out (`reason`: `LEFT` or `KICKED`) | All room members, the kicked user included |
| `MeetingParticipantClashed` | A second session of the same user joins (first session is kicked) | The displaced session only |
| `MeetingAudioStreamChanged` | A participant's audio is muted/unmuted (by self or moderator) | All meeting participants |
| `MeetingAudioAnswered` | WebRTC answer for the audio PeerConnection is ready | The requesting participant only |
| `MeetingMediaStreamChanged` | A participant's video or screen stream toggles on or off | All meeting participants |
| `MeetingSdpOffered` | Video server sends a new SDP offer for renegotiation | The relevant participant |
| `MeetingSdpAnswered` | WebRTC answer for a media PeerConnection is ready | The requesting participant only |
| `MeetingParticipantTalking` | Video server detects a change in talking activity | All meeting participants |
| `MeetingParticipantSubscribed` | Video server confirms stream subscriptions for a participant | The subscribing participant only |
| `MeetingRecordingStarted` | Recording begins | All meeting participants |
| `MeetingRecordingStopped` | Recording ends | All meeting participants |
| `MeetingParticipantHandRaised` | A hand is raised or lowered (by participant or moderator) | All meeting participants |
| `MeetingParticipantHandRaisedList` | A participant joins a meeting that already has hands raised (initial state sync) | The joining participant only |

**Chat and presence events** (`WsEvent` family):

| Event | Emitted when | Audience |
|---|---|---|
| `MessageReceived` | `POST /rooms/{roomId}/messages` or attachment upload completes | All room members, each with the same `tempId` echo (see below) |
| `MessageForwarded` | `POST /rooms/{roomId}/forward` | All members of the target room |
| `MessageEdited` | `PUT .../messages/{messageId}/edit` | All room members |
| `MessageDeleted` | `DELETE .../messages/{messageId}` | All room members |
| `MessagePinned` | `PUT .../messages/{messageId}/pin`, also when it replaces the current pin | All room members |
| `MessageUnpinned` | `DELETE .../messages/{messageId}/pin` of the room pin (unpinning any other message is a 204 no-op: no system line, no event), or `DELETE .../messages/{messageId}` of the pinned message (sent right after `MessageDeleted`, `unpinnedBy` = the deleter) | All room members |
| `ReactionChanged` | `PUT` (`added` or `updated`) or `DELETE` (`removed`) `.../reaction`; a same-emoji `PUT` and a `DELETE` without a reaction send nothing | All room members |
| `ReadUpdated` | `PUT /rooms/{roomId}/read` that moves the marker forward (a same or older item writes nothing and sends nothing) | Room members who can see the item (§8) |
| `PresenceChanged` | A user opens their first or closes their last WebSocket, across all instances | Online users sharing at least one room with the affected user |
| `Typing` | Client sends a `Typing` WebSocket action | All room members except the sender |

### Chat message event details

`MessageReceived` and `MessageForwarded` carry a nested `message` object of the `TimelineMessage`
shape (full message payload including id, text, attachments, reply chain, etc.).

`MessageReceived` additionally carries a top-level `tempId`: the value the sender passed to
`POST /rooms/{roomId}/messages` or to the attachment upload (absent when the request had none). It is sent to
**every room member**, the sender included; a client that has no placeholder with that `tempId` ignores it.
Use it to reconcile optimistic-UI placeholders: match the `tempId` you sent in the REST request to the `tempId`
in the event, then replace the placeholder with the real message. Do not use a client-generated id — message
ids are server-assigned. The `201` response carries the same message: reconcile on whichever arrives first.

Delta events (`MessageEdited`, `MessageDeleted`) are intentionally thin: they reference the target
message via `messageId` (a foreign key) and carry only the changed fields — `text` and `editedAt`
for edits; `deletedBy` and `deletedAt` for deletes. Clients update their local copy in place
rather than re-fetching.

`MessagePinned`, `MessageUnpinned`, and `ReactionChanged` likewise identify the message by `messageId`
and carry only the delta (pin actor/timestamp, or reaction emoji + operation, with `previousReaction` on `updated`).

**Events that create a system line.** Some actions persist a system event (a `chats.system_event`
row, exposed as `SystemEvent{id, actorId, ...}` in the timeline) and announce it through the events
below. Each carries the author and `systemEventId`, the id of the row created by the same action
(omitted when the action creates none, e.g. meetings in GROUP rooms). The author always equals the
row's `actorId`, and `systemEventId` is the id to use in `GET /rooms/{roomId}/timeline` and in
`PUT /rooms/{roomId}/read` `{itemId}`, so a live line reconciles with the timeline row and can be
counted as unread when the author is not the current user. The row is committed before the event is
dispatched.

Next to every `systemEventId` the event carries `systemEventCreatedAt`, the row's
`createdAt`: the same instant as the timeline item's `createdAt` and as the `itemCreatedAt` that
`PUT /rooms/{roomId}/read` with that id stores. Date a live line with it: events carry no
generation time, and it is the value the read marker stores. It is
present exactly when the id is. Compare it as an instant; the offset may differ from the timeline's.

| Event | System line | Author field | `systemEventId` |
|---|---|---|---|
| `MessagePinned` | `MESSAGE_PINNED` | `pinnedBy` | always |
| `MessageUnpinned` | `MESSAGE_UNPINNED` | `unpinnedBy` (the deleter when the pinned message is deleted) | always; nothing is written or sent when the message was not pinned |
| `RoomMemberAdded` | `MEMBER_ADDED` | `addedBy` | always |
| `RoomMemberRemoved` | `MEMBER_REMOVED` | `removedBy` (the leaving user on self-leave; the first room owner when the removal is automatic, i.e. temporary-room clean-up, as the release did) | always |
| `MeetingStarted` | `MEETING_STARTED` | `starterUser` | ONE_TO_ONE rooms only |
| `MeetingStopped` | `MEETING_ENDED` | `endedBy` (the user whose action stopped the meeting) | ONE_TO_ONE rooms only, and only if the meeting had started |
| `MeetingDeclined` | `MEETING_DECLINED` | `userId` (the decliner) | ONE_TO_ONE rooms only |

Every system line has a `content` JSON object, returned parsed by the timeline. `<user>` is a user id,
`<message>` a message id, `<meeting>` a meeting id. Rows imported from MongooseIM carry the same keys.

| System line | Written when | `actorId` | `content` |
|---|---|---|---|
| `ROOM_CREATED` | Room creation (first row of every room) | the creator | `{"creatorId": <user>}` |
| `MEMBER_ADDED` | Room creation (one row per invited member, GROUP and TEMPORARY rooms) and `POST /rooms/{roomId}/members` (one row per added member) | the user who added | `{"addedByUserId": <user>, "addedUserIds": [<user>]}`, always exactly one id |
| `MEMBER_REMOVED` | A member is removed, leaves, is kicked from a temporary room's meeting, or is removed automatically (temporary-room clean-up) | the remover (see `removedBy` above) | `{"removedByUserId": <user>, "removedUserId": <user>}` |
| `MESSAGE_PINNED` | `PUT .../messages/{messageId}/pin` | the pinner | `{"pinnedBy": <user>, "messageId": <message>}` |
| `MESSAGE_UNPINNED` | `DELETE .../messages/{messageId}/pin` of the current pin, or deletion of the pinned message | the unpinner or the deleter | `{"unpinnedBy": <user>, "messageId": <message>}` |
| `MEETING_STARTED` | A ONE_TO_ONE meeting starts | the starter | `{"startedBy": <user>, "meetingId": <meeting>}` |
| `MEETING_ENDED` | A ONE_TO_ONE meeting that had started stops | the user whose action stopped it | `{"endedBy": <user>, "meetingId": <meeting>, "startedAt": <epoch milliseconds, number>, "durationSec": <seconds, number>}`; `durationSec` is the whole seconds between the meeting start and the line's `createdAt`, both database times |
| `MEETING_DECLINED` | `POST /meetings/{meetingId}/decline` in a ONE_TO_ONE room | the decliner | `{"declinedBy": <user>, "meetingId": <meeting>}` |
| `ROOM_NAME_CHANGED` | `PUT /rooms/{roomId}`, the name actually changed | the current user | `{"changedBy": <user>, "name": <new name>}` |
| `ROOM_DESCRIPTION_CHANGED` | `PUT /rooms/{roomId}`, the description actually changed (also to `""`) | the current user | `{"changedBy": <user>, "description": <new description>}` |
| `ROOM_PICTURE_UPDATED` | `PUT /rooms/{roomId}/picture` | the current user | `{"updatedBy": <user>}` |
| `ROOM_PICTURE_DELETED` | `DELETE /rooms/{roomId}/picture` | the current user | `{"deletedBy": <user>}` |
| `ROOM_HISTORY_CLEARED` | `PUT /rooms/{roomId}/clear` on a TEMPORARY room (the owner clears for everyone) | the owner | `{"clearedBy": <user>}` |

An update that changes nothing writes no event. If name and description change in one request, two rows are
written, name first, each with its own database time (strictly increasing). `ROOM_HISTORY_CLEARED` is written after the purge, so it is
the only row left in the room; its `createdAt` is the `clearedAt` returned by `PUT /rooms/{roomId}/clear` and
carried by `RoomHistoryCleared`. The per-user clear of GROUP and ONE_TO_ONE rooms (`cleared_at`) writes no
event.

| Event | System line | Author field | `systemEventId` |
|---|---|---|---|
| `RoomNameChanged` | `ROOM_NAME_CHANGED` | `updatedBy` (always) | `systemEventId`, always |
| `RoomDescriptionChanged` | `ROOM_DESCRIPTION_CHANGED` | `updatedBy` (always) | `systemEventId`, always |
| `RoomPictureChanged` | `ROOM_PICTURE_UPDATED` | `updatedBy` (always) | `systemEventId`, always |
| `RoomPictureDeleted` | `ROOM_PICTURE_DELETED` | `deletedBy` (always) | `systemEventId`, always |
| `RoomHistoryCleared` | `ROOM_HISTORY_CLEARED` | `clearedBy` | `systemEventId`; both present only for TEMPORARY rooms, absent for the per-user clear |

A member add writes one `MEMBER_ADDED` row per added user (`addedUserIds` holds that single user;
the rows of one request are written in request order, each with its own database time) and sends one `RoomMemberAdded` per user,
each carrying the `systemEventId`/`systemEventCreatedAt` of its own row, to every member of the room
after the add (the added users included). A user listed twice is added once; an empty list is
rejected with 400. Room creation lines are not announced through these events.

`MessageReceived` is the event for both a sent message and an attachment upload.

**Ordering.** Every time field an event carries is the stored value of the object it describes (the
same value REST returns), except the uplink
`changedAt` (client value). Events have no `sentDate`, and `Typing` carries no time.
FIFO holds only for events published one after another by the same request on
one node; events from different nodes or threads can arrive in any order, so clients insert by
`(createdAt, id)` — that matches the server's own ordering (`ORDER BY createdAt, id`).

**Times.** Every stored time (`createdAt`, `pinnedAt`, `clearedAt`, markers, `joinedAt`, ...) is read from
the PostgreSQL clock in the statement that writes the row: a UTC instant with microsecond precision
(`TIMESTAMPTZ`). The serialised offset may vary, so compare times as instants, never as strings.

- **Keep full precision in cursors.** A client that truncates a time to milliseconds can skip or repeat
  items. `GET /rooms/{roomId}/timeline` with `beforeId`, `afterId` or `aroundId` anchors the page on the
  stored time of that item, so the `before`, `after` or `around` value is not trusted to the microsecond.
  `GET /rooms/{roomId}/messages/search` takes `beforeId` the same way: send it with `before`.
- **Lines of one action are ordered by write.** There are no synthetic offsets: room creation writes
  `ROOM_CREATED` then one `MEMBER_ADDED` per member, a bulk add writes its lines in request order, a name and
  description change writes name first. Each line has its own, strictly increasing time.
- **Room creation:** the members' `joinedAt` follows the creation lines, and these lines are not unread.
  A bulk add writes its lines after the new subscriptions: they are unread for existing and added members,
  not for the adder.
- **Pins:** the `MESSAGE_PINNED` line's `createdAt` equals the pin's `pinnedAt`. `MessagePinned.timestamp`
  and `systemEventCreatedAt` carry it; `MessageUnpinned.timestamp` is the `MESSAGE_UNPINNED` line's `createdAt`.
- **Attachments:** an attachment's `createdAt` (gallery order) equals its message's `createdAt`, also for a
  forwarded copy.
- **WebSocket event times** and their stored source:
  - `MessageDeleted.deletedAt` = the message's `deletedAt` (one clock read with its `updatedAt`).
  - `MessagePinned.timestamp` / `MessageUnpinned.timestamp`: see Pins.
  - `ReactionChanged.updatedAt` (`added`, `updated`) = the reaction's stored `updatedAt`, the value REST returns
    in `users[].updatedAt`; `ReactionChanged.deletedAt` (`removed`) = the database time of the delete (not
    stored). Order reactions of one user by `updatedAt` / `deletedAt`, comparable with the timeline
    `users[].updatedAt`.
  - `MeetingCreated.createdAt` = the meeting's `createdAt`.
  - `MeetingParticipantJoined.joinedAt` = the REST `joinedAt`; the event is published after the participant is
    stored, and a re-join after a clash keeps the first `joinedAt`.
  - `MeetingStopped.durationSec` = the `MEETING_ENDED` line's `durationSec`, present exactly when
    `systemEventId` is; show it instead of computing a duration client-side.
  - `MeetingRecordingStarted.startedAt` (Advanced edition): the stored recording start.
  - `PresenceChanged.lastActivity`: see the presence notes in §3.

## 5. WebSocket messages (client → server)

Only two inbound messages are handled: `Typing` (see §3) and `ping`. Anything else gets an `Error`
frame. Message writes are REST-only — there is no WebSocket send/edit/delete/forward.

## 6. Operations whose path did not change

These were already plain REST and never touched XMPP. Same method, same path, same behaviour.

| Domain | Operations |
|---|---|
| Rooms | `listRooms`, `insertRoom`, `getRoom`, `updateRoom`, `deleteRoom`, `getRoomPicture`, `updateRoomPicture`, `deleteRoomPicture`, `muteRoom`, `unmuteRoom`, `clearRoomHistory`, `getMeetingByRoomId` |
| Members | `listRoomMembers`, `insertRoomMembers`, `deleteRoomMember`, `insertOwner`, `deleteOwner`, `updateRoomOwners` |
| Attachments | `listRoomAttachmentsInfo`, `insertAttachmentMultipart`, `bulkDeleteRoomAttachments`, `deleteAttachment`, `getAttachmentInfo`, `getAttachment` |
| Preview | `getImagePreview`, `getImageThumbnail`, `getPdfPreview`, `getPdfThumbnail`, `getVideoPreview`, `getVideoThumbnail` |
| Meetings | `listMeeting`, `createMeeting`, `getMeeting`, `deleteMeeting`, `startMeeting`, `stopMeeting`, `joinMeeting`, `leaveMeeting`, `kickMeetingParticipant`, `declineMeeting` |
| Meeting media / RTC | `updateMediaStream`, `answerRtcMediaStream`, `updateSubscriptionsMediaStream`, `updateAudioStream`, `offerRtcAudioStream`, `iceRestartAudio`, `iceRestartVideo`, `iceRestartScreen`, `updateHandStatus` |
| Users / info | `getUsers`, `getUser`, `getCapabilities`, `getToken` |
| Health | `getHealthStatus`, `isLive`, `isReady` |

These keep their method and path; the rooms, members and meetings operations now also write the system
events listed in §4. Room and Meeting WebSocket events were already delivered over this socket, never over
XMPP; several of them now carry extra fields (the author and the `systemEventId`/`systemEventCreatedAt` of
the system line, see §4).

Attachment upload changed:

- `insertAttachmentMultipart` is `POST /rooms/{roomId}/attachments` (it was `PUT`) with the form fields
  `file`, `contentLength` (required), `description`, `replyToId`, `area` and `tempId`. The message id is
  generated by the server. It answers `201` with the created `Message`, and `404` when `replyToId` is not a
  message of the room visible to the caller. The notification is a `MessageReceived` event (it was an
  `attachmentAdded` stanza).
- The `application/octet-stream` upload (`insertAttachment`, file metadata in headers) was removed.
- Text parts (`contentLength`, `description`, `replyToId`, `area`, `tempId`) without a `Content-Type` are read as UTF-8; a part's explicit charset is honoured. Send the
  caption (`description`) as raw UTF-8 text, not escaped, ideally with `Content-Type: text/plain; charset=UTF-8`
  on the part. The `file` part's file name is either the raw name or the whole name written as `\uXXXX`
  escapes (what the official clients send); a name that cannot be decoded answers `400`.
- After a successful text send or attachment upload (not a `tempId` duplicate) the server calls the registered
  `MessageSentListener` extensions with the message text or the caption (`""` when there is none); which
  messages they act on is up to each listener. They are also called after a message edit (text = the new
  text) and after every reaction set (added, changed or set again with the same value; text = the emoji); a
  reaction removal, a forward and a delete do not call them. An edit or reaction may target a message older than some members'
  visibility floor (§8): a listener that notifies room members must not reach members whose timeline hides that
  message. None is registered by default.

## 7. Removed, with no replacement

| Old operation | Notes |
|---|---|
| Roster / contact list (IQ `jabber:iq:roster`) | The roster concept is gone. There is no contacts endpoint. Presence no longer depends on mutual subscriptions — it follows shared rooms. |
| Mutual subscription on 1:1 room creation | Was a server-side roster side effect; no equivalent and none needed. |
| Affiliation messages (`urn:xmpp:muclight:0#affiliations`) | Were already superseded by configuration messages; now `RoomMemberAdded` / `RoomMemberRemoved`. |

Room configuration messages (`roomNameChanged`, `roomPictureUpdated`, `memberAdded`, …) were XMPP
notifications, not operations — they are now the corresponding `Room*` events in §4.

## 8. History visibility (`clearedAt` floor)

Each member has a visibility floor, `clearedAt`: the instant of their last per-user clear
(`PUT /rooms/{roomId}/clear` on a GROUP or ONE_TO_ONE room), or the instant they were added with
`historyCleared: true`. As in 1.x, the floor hides the messages of the conversation and nothing that refers to
them. The server enforces it; clients never filter by date themselves.

- A member sees only the items created strictly after their `clearedAt` in the timeline, search, export and
  inbox (`lastItem` and unread counters).
- Cursor ids (`beforeId`, `afterId`, `aroundId` of the timeline, `beforeId` of the search) at or below your
  floor are treated exactly like unknown ids.
- Marking as read an item at or below your floor answers `404`. Read markers of other users (timeline
  `markers`, `/inbox` `markers`, `GET /rooms/{roomId}/read`) are clamped to your `clearedAt`. Only current
  members have a marker in these responses: the marker of a user who left or was removed is hidden, and it
  comes back if the user is added again. The schema is unchanged. `ReadUpdated` is sent only to the members who
  can see the item that was read.
- **Everything that refers to a message ignores the floor.** Attachments (list, info, download, preview,
  thumbnail), quotes (`repliedMessage` and `replyToId` in REST responses and in WebSocket events) and the room
  pin with its attachment are returned whatever your `clearedAt`. A member who cleared the history, or was added
  without it, still sees in the media gallery the files sent before, the quotes of older messages and the pin.
- Actions on a message need only your membership and a message of the room: reply (`replyToId`), forward
  source, pin, reactions, and edit or delete of your own messages work also on messages below your floor.
  `MessageEdited`, `MessageDeleted` and `ReactionChanged` go to all room members, so quotes, pin and attachment
  list stay current for every member.
- Edit and delete of a message that is unknown to a member or in another room answer `404` (earlier builds:
  `403`); non-members still get `403`.
- Earlier 2.0.0 builds also hid attachments, quotes and the pinned attachment below the floor, and answered
  `404` to the actions above on such messages. A client written for them can drop its own date checks.
- `historyCleared` in `POST /rooms/{roomId}/members`: `true` means the new member does **not** see the messages
  sent before they were added (their `clearedAt` is set to the time of the add and returned as `clearedAt`);
  `false` (the default) gives them the whole history.
- A TEMPORARY-room clear (`PUT /rooms/{roomId}/clear` by an owner) does not use the floor: it deletes the
  room's messages, attachments and system lines for everyone and leaves one `ROOM_HISTORY_CLEARED` row.

## 9. Limits and validation

The authoritative bounds are in `api.yaml`; a request outside them answers `400`.

| Input | Rule |
|---|---|
| `text` of `POST /rooms/{roomId}/messages` | Required and not blank (only spaces or control characters answers `400`); at most 8192 characters (UTF-16 code units) |
| `tempId` of the send and of the attachment upload | Optional; at most 64 characters |
| `limit` of `GET /rooms/{roomId}/timeline` and `GET /rooms/{roomId}/messages/search` | 1 to 200; search defaults to 50 |
| `limit` of `GET /rooms/{roomId}/attachments` | 1 to 100; defaults to 10 |
| `reaction` of `PUT /rooms/{roomId}/messages/{messageId}/reaction` | 1 to 32 UTF-16 code units; blank answers `400` |
| `POST /rooms/{roomId}/members` body | At least one member (`[]` answers `400`); a repeated user id is added once |
| `POST /presence/batch` | At most 100 user ids |
| `description` (caption) of the attachment upload | At most 8192 characters |
| `text` of `PUT .../messages/{messageId}/edit` | At most 8192 characters |
| Age of the message for `PUT .../messages/{messageId}/edit` and `DELETE /rooms/{roomId}/messages/{messageId}` | At most the caller's `carbonioWscMessageEditTimeLimit` / `carbonioWscMessageDeleteTimeLimit` (LDAP duration; missing means no edit or delete; 10 minutes for guests), on the server clock; older answers `403` |
| `area` of the attachment upload | At most 64 characters |
| `file` name of the attachment upload | The raw name, or the whole name written as `\uXXXX` escapes; a name that cannot be decoded, or longer than 256 characters once decoded, answers `400` |

## 10. Client/server compatibility and upgrade

A 2.0.0 server accepts only the API versions listed in `x-supported-versions` of `api.yaml` (today `2.0.0`).
1.x clients cannot work with a 2.0.0 server: REST rejects their version. The WebSocket still accepts a
handshake without a sub-protocol as `1.6.0` (§4), but that alone is not usable.

| Client | Legacy backend (API 1.6.x, MongooseIM) | 2.0.0 backend |
|---|---|---|
| 1.x web or mobile app (API 1.6.x + XMPP) | Works | Does not work: REST calls that send `X-WSC-API-VERSION: 1.6.x` answer `422` (header `2.0.0`), a WebSocket handshake that offers only 1.6.x answers `400`, and the XMPP endpoint `/services/messaging/ws-xmpp` is no longer served once `carbonio-message-dispatcher` is stopped (step 2). The app must be updated. |
| 2.0.0 web or mobile app | Does not work: REST calls answer `422` with a lower version in the header, or (backends older than API versioning) succeed without any `X-WSC-API-VERSION` header (see "Which backend am I talking to?"); the app must ask for a server upgrade | Works |
| Internal callers that send no `X-WSC-API-VERSION` | Works | Works (not version-checked) |

Upgrade procedure (administrators):

1. Plan the server upgrade together with the clients: 1.x apps stop working as soon as the server runs 2.0.0,
   and 2.0.0 apps do not work with a legacy server. Mobile users need an app version that speaks API 2.0.0.
2. **Stop `carbonio-message-dispatcher` (MongooseIM) and `carbonio-push-connector` on every node before
   upgrading** and keep both stopped and disabled afterwards. The push connector is no longer used in 2.0.0
   (nothing calls it) and it keeps connections to the WSC database.
   Keep the dispatcher database (`carbonio-message-dispatcher-db`) running and reachable: the import reads it.
3. Upgrade `carbonio-ws-collaboration`. At the first start, Flyway runs `V2_0_1__migrate_mongoose_data` once:
   it imports messages, system lines, edits, reactions, pins, read markers and last-seen times from
   the MongooseIM database. It never runs again. If the dispatcher database cannot be read, the start fails
   and the import is retried at the next start; if the dispatcher database credentials are missing from
   Consul, the database does not exist or it has no MongooseIM tables, it logs
   `MongooseIM import skipped: <reason>` and is recorded as done: it is never retried. If you expected data,
   check this line before going live.
   Imported times are the exact MAM microsecond instants (UTC); ties are repaired by adding 1 µs. Data
   already in 1.x columns is converted once, by the Flyway migration, with the zone of the service JVM (region id, UTC
   or fixed offset: the startup log shows the expression used), into `timestamptz` columns of new 2.0 tables.
   The 1.x tables move untouched (data, constraints, indexes) to the schema `chats_v1`: 2.x never reads or writes
   them, they exist for the rollback.
   After the upgrade the service has no zone dependency: every API time is a UTC instant.
4. Check the WSC log for `MongooseIM import completed: rooms=… messages=…`. The warning
   `other sessions are connected to the MongooseIM database` means MongooseIM was still running during the
   import.
5. Anything written to MongooseIM after the import (for example by a 1.x client talking to a dispatcher that
   was left running) is never imported and is lost for 2.0.0 users. Step 2 prevents it.
6. `/etc/zextras/service-discover/carbonio-ws-collaboration.hcl` is now generated by the setup from the package
   template: local edits to it are overwritten. After the package upgrade run `pending-setups -a` so the file is
   rendered before the service is registered again.
7. `pending-setups` does not wait for the import: the setup restarts the service without blocking and returns in a
   few seconds, while the service runs the import before it reports ready (92 s in the 2026-11-06 rehearsal).
   Meanwhile `systemctl status carbonio-ws-collaboration` shows `activating` and the current step; follow
   `journalctl -u carbonio-ws-collaboration -f` until the line of step 4 appears. Do not stop the service during
   the import.
8. On deb the service stays stopped from the package upgrade until `pending-setups` runs. On rpm the 1.x service
   keeps running until the setup restarts it.
9. On a 1.x → 2.0 upgrade with rpm, the old service hcl (a 1.x config file) disappears with the 1.x package and
   the service is not registered in Consul until the setup renders it again (step 6).
10. The service unit has `TimeoutStartSec=120s`. While the Flyway migrations run, the service extends the start
    timeout by 120 s every 30 s for as long as the migration progresses (a migration step starts or ends, imported
    rows, or the database backend is actively executing a statement); the current step is shown in
    `systemctl status`. If nothing progresses for 10 minutes the extension stops and systemd kills and restarts the
    service. Override the window and the stall limit with `WSC_MIGRATION_EXTEND_SECONDS` and
    `WSC_MIGRATION_STALL_SECONDS` (environment of the unit).
    Each Flyway migration commits on its own: after a failed start the next start resumes from the migration
    that failed. With several WSC nodes one node runs the migrations; the others wait about 50 s for the
    Flyway lock, exit with `Number of retries exceeded while attempting to acquire PostgreSQL advisory lock`
    and are restarted by systemd until the migrations are done. These errors are expected.
11. Rollback to 1.x: stop the service on every node, then run the installed script
    `/usr/share/carbonio/carbonio-ws-collaboration/rollback-2.0-to-1.x.sql` on the WSC database BEFORE reinstalling
    the 1.x package (the downgrade removes the file). From root's shell:
    `su - postgres -c "psql -d carbonio-ws-collaboration-db -v ON_ERROR_STOP=1" < /usr/share/carbonio/carbonio-ws-collaboration/rollback-2.0-to-1.x.sql`
    (`-f` with the same path also works: `postgres` can read `/usr/share`, not `/root`). Then reinstall the 1.x
    package and start `carbonio-message-dispatcher` and `carbonio-push-connector` again. On RHEL move
    `/etc/zextras/service-discover/carbonio-ws-collaboration.hcl` away before `dnf downgrade`, so the 1.x package
    installs its own (otherwise RPM keeps the 2.0 file and writes the 1.x one as `.rpmnew`); on Ubuntu install the
    1.x deb with `-o Dpkg::Options::=--force-confask -o Dpkg::Options::=--force-confnew`. The script refuses to run (and changes nothing) if `chats_v1` is missing; that is
    expected only after an upgrade that failed before `2.0.0` was applied: the database is still 1.x and needs no
    script. It works the same after a completed upgrade and after one that stopped halfway (for example an import
    that failed after `2.0.0` moved the 1.x tables to `chats_v1`): it drops every 2.x table, moves the 1.x tables back from `chats_v1` to `chats`, drops `chats_v1` and removes the 2.x
    Flyway history: the 1.x tables are exactly as they were before the upgrade, so anything changed on 2.x (rooms,
    members, settings, messages) is lost. Messages and other items written on 2.x are not visible to 1.x.
