# API & WebSocket Versioning Log

This document tracks internal changes related to API versioning, both for the REST API and the WebSocket.

---

## Version 1.7.0

### Changes (1.7.0)

The videoserver is LiveKit: the browser negotiates media with it directly, so WSC no longer relays
SDP. Clients of earlier versions keep every other endpoint and event, but cannot send or receive
meeting media.

- **API**: Added GET `/meetings/{meetingId}/media/connection` — returns `MediaConnection
  { path, token }`: `path` is the videoserver signalling path relative to the current host
  (`/services/videoserver`, with `/<service_id>` appended in the Advanced edition), `token` the access
  token for the meeting's media room (valid 5 minutes to connect; the videoserver refreshes it while
  connected). The room is created on the videoserver if needed. `404 Not Found` when the meeting does
  not exist or the user is not one of its participants, `400 Bad Request` when the meeting is not
  active, `424 Failed Dependency` when no videoserver is reachable.
- **API**: Added POST `/meetings/{meetingId}/media/diagnostics` — body `MediaDiagnostics
  { events: [ { ts, kind, data } ] }` (1 to 200 events; `ts` epoch milliseconds, `kind` 1 to 64
  characters, `data` any JSON object): the client's videoserver event log. Each event is written to
  the server log at INFO as one line, `media-diag meeting=<id> user=<id> ts=<ts> kind=<kind>
  data=<compact JSON>`, without control characters and cut at 2 KiB. Nothing is stored, no event is
  sent, `204 No Content`. `404 Not Found` unless the caller is a participant of the meeting or
  stopped being one in the last 10 minutes (as seen by the server instance that handles the call),
  `413 Payload Too Large` over 64 KiB or 200 events, `429 Too Many Requests` for a second call by
  the same user within a second, `400 Bad Request` for a malformed body.
- **API**: Removed PUT `/meetings/{meetingId}/media`, `/media/answer`, `/media/subscribe`,
  `/media/quality`, `/audio/offer`, `/audio/iceRestart`, `/video/iceRestart` and
  `/screen/iceRestart`, with `MediaStreamSettings`. POST `/meetings/{meetingId}/join` takes no body
  (`JoinSettings` removed). Call state lives on the videoserver: the client publishes, mutes and
  unpublishes its own tracks, and the meeting participants see the state from the videoserver room.
- **API**: Removed `audioStreamEnabled`, `videoStreamEnabled`, `screenStreamEnabled` and
  `handRaisedAt` from `Participant`.
- **API**: PUT `/meetings/{meetingId}/audio` is only the moderator mute: `{ "enabled": false,
  "userToModerate": "<uuid>" }` with a target other than the caller, else `400 Bad Request`;
  `403 Forbidden` when the caller is not a moderator. It mutes the target's microphone on the
  videoserver (soft mute: the user can unmute) and, when a microphone was muted, sends the target
  alone a reliable videoserver data packet on topic `carbonio.moderation`:
  `{"type":"microphoneMuted","moderatorId":"<uuid>"}`. No `/events` event. `424 Failed Dependency`
  when the videoserver fails the mute.
- **API**: PUT `/meetings/{meetingId}/hand` keeps its body and permission rules and sets the
  videoserver participant attribute `hand_raised_at` (WSC time, ISO-8601 UTC with milliseconds;
  deleted to lower the hand). Nothing is stored and no `/events` event is sent. When a moderator
  lowers another participant's raised hand, that participant alone then receives a reliable
  videoserver data packet on topic `carbonio.moderation`:
  `{"type":"handLowered","moderatorId":"<uuid>"}`. `424 Failed Dependency` when the participant is
  not connected to the videoserver room or the update fails.
- **API**: Every start of a meeting opens a new videoserver room named with a random UUID (the
  session room); the `MediaConnection` token names it, never the meeting id, and a restarted meeting
  gets a new room and needs a new token. `424 Failed Dependency` from `/media/connection` also when an
  active meeting has no session room (started before this version).
- **API**: POST `/meetings/{meetingId}/kick` and `/meetings/{meetingId}/stop` (and the other ways a
  meeting stops) send their event, then at once remove the participant from the videoserver room,
  revoking their tokens, or delete the room. A failure of that removal is logged and no longer turns
  the response into `424 Failed Dependency`.
- **Presence**: Meeting presence follows the videoserver. A participant leaves the meeting
  (`MeetingParticipantLeft`, reason `LEFT`) when they leave the videoserver room, including after
  the videoserver gives up on a lost connection, or when they have not been connected to it for about
  60 to 80 seconds (never connected, or a missed notification). Closing the `/events` WebSocket no
  longer removes a meeting participant after 30 seconds.
- **API (internal)**: Added POST `/videoserver/webhooks`, called only by the videoserver with a
  LiveKit webhook: `Authorization` carries a JWT signed with the videoserver API key, whose `sha256`
  claim is the hash of the body; anything else gets `401 Unauthorized`. Not part of the client API.
- **WebSocket (outbound)**: Removed `MeetingAudioAnswered`, `MeetingSdpOffered`,
  `MeetingSdpAnswered`, `MeetingParticipantTalking`, `MeetingParticipantSubscribed`,
  `MeetingParticipantUplinkStatusChanged`, `MeetingAudioStreamChanged`, `MeetingMediaStreamChanged`,
  `MeetingParticipantHandRaised` and `MeetingParticipantHandRaisedList`: the videoserver provides
  these to the client.
- **WebSocket (inbound)**: Removed the `UplinkStatusUpdate` and `IceRestart` frames (now ignored):
  a meeting participant keeps their seat through the videoserver connection, not the events socket.

---

## Version 1.6.16

### Changes (1.6.16)

- **API**: Added POST `/meetings/{meetingId}/kick` endpoint (`KickParticipant` body:
  `{ "userToModerate": "<uuid>" }`, required) — kicks the specified participant out of the meeting.
  **Only a moderator (room owner) who is in the meeting can kick**: guests and non-owner members get
  `403 Forbidden`. A moderator cannot kick itself (`400 Bad Request`, use `/leave`), and kicking is
  not allowed in one-to-one meetings (`400 Bad Request`); a missing `userToModerate` returns
  `400 Bad Request`;
  `404 Not Found` when the meeting does not exist, or when the moderator or the user to kick is not a
  meeting participant. Returns `204 No Content` on success. Temporary room members are removed from
  the room when kicked (so in a virtual room they have to go through the waiting room again to rejoin).
- **WebSocket (outbound)**: `MeetingParticipantLeft` now always carries a `reason` field (`LEFT` |
  `KICKED`): `KICKED` when a moderator removed the participant, `LEFT` for every other exit (leave,
  removal from the room, disconnection). Every room member (kicked user included) receives it.

---

## Version 1.6.15

### Changes (1.6.15)

- **API**: Added `videoSimulcastTiers` capability field to the capabilities response — returns a list
  of `SimulcastTier { name, height }` objects describing the supported simulcast tiers for video.
- **API**: Added PUT `/meetings/{meetingId}/media/quality` endpoint (`MediaQualityRequest` body:
  `userId`, `type`, `mid`, `substream`, optional `temporal`) — lets a subscriber select the
  simulcast spatial/framerate layer for a received video feed.
- **WebSocket (inbound)**: Added `UplinkStatusUpdate` frame — clients send `{ meetingId, changedAt,
  networkScore?, maxUplinkTier?, maxHardwareTier?, to? }` to report their own uplink status.
  `changedAt` is the client wall-clock epoch-ms timestamp; `networkScore` is a 0-10 tier-weighted
  score (omitted when the connection is lost); `maxUplinkTier` / `maxHardwareTier` are publisher
  webcam tiers (`0=LOW`, `1=MEDIUM`, `2=HIGH`, out-of-range values are dropped). Without `to` the
  status is broadcast to all meeting participants; with `to` it is sent only to that participant.
  Frames missing `meetingId` or `changedAt`, or sent by a non-participant, are ignored.
- **WebSocket (outbound)**: Added `MeetingParticipantUplinkStatusChanged` event — relays a
  participant's `UplinkStatusUpdate`; carries `meetingId`, `userId`, `changedAt` and, when present,
  `networkScore`, `maxUplinkTier`, `maxHardwareTier`.

---

## Version 1.6.14

### Changes (1.6.14)

- **API**: Extended GET `/rooms/{roomId}/attachments` with a new optional `mimeTypeCategory`
  query parameter (enum: `IMAGES` | `VIDEOS` | `DOCUMENTS`). `IMAGES` and `VIDEOS` filter by their
  respective MIME type prefix (`image/`, `video/`); `DOCUMENTS` filters every other MIME type
  (including audio). The parameter is mutually exclusive with the existing free-text `mimeType`
  filter: supplying both in the same request returns `400 Bad Request`.
- **API**: Extended the GET `/rooms/{roomId}/attachments` response with a new `total` field — the
  total number of attachments matching the requested room and filters, excluding cursor pagination.
- **API**: Added GET `/preview/video/{fileId}/{area}/` endpoint — returns a preview (the video's
  first frame, as an image) of the video identified by `fileId`, scaled to `area` (`width x height`, e.g. `320x240`).
  Optional query parameters mirror the image preview endpoint: `quality` (image quality enum), `output_format` (output
  image format enum) and `crop` (boolean, default `false`)
- **API**: Added GET `/preview/video/{fileId}/{area}/thumbnail/` endpoint — returns a thumbnail (the
  video's first frame, as an image) of the video identified by `fileId`, scaled to `area` (`width x height`, e.g.
  `320x240`). Optional query parameters mirror the image thumbnail endpoint: `quality` (image quality enum),
  `output_format` (output image format enum) and `shape` (`Rounded` | `Rectangular`, default `Rectangular`).

---

## Version 1.6.13

### Changes (1.6.13)

- **API**: Added PUT `/meetings/${meetingId}/screen/iceRestart` endpoint — triggers WebRTC
  ICE restart for the current user's screen-share (publisher) stream. Mirrors the existing
  video ICE restart; the inbound side is already covered by the video ICE restart endpoint.

---

## Version 1.6.12

### Changes (1.6.12)

- **API**: Extended GET `/rooms/{roomId}/attachments` with 8 new optional query parameters:
  - `userId` (UUID) — filter attachments by uploader
  - `mimeType` (string) — filter by exact MIME type or prefix (e.g. `image/`)
  - `timestampAfter` (date-time) — filter attachments created strictly after this timestamp
  - `timestampBefore` (date-time) — filter attachments created strictly before this timestamp
  - `minSize` (int64) — filter attachments with size ≥ N bytes
  - `maxSize` (int64) — filter attachments with size ≤ N bytes
  - `orderBy` (enum: `createdAt` | `size`, default `createdAt`) — field to sort by;
      switching to `size` changes the keyset pagination cursor
  - `orderDirection` (enum: `asc` | `desc`, default `desc`) — sort direction
- **API**: Added DELETE `/attachments` endpoint — bulk deletes a list of attachments by their identifiers.
  The request body is `{ "attachmentIds": ["uuid", ...] }` (min 1 item). The requesting user must own
  each attachment or be a room owner of the attachment's room. Guests are forbidden.

---

## Version 1.6.11

### Changes (1.6.11)

- **WebSocket**: Added `MessageBrokerDisconnected` event — emitted when the backend loses the
  connection to the message broker, so clients can surface a degraded-state indicator.
- **WebSocket**: Added `MessageBrokerRestored` event — emitted when the backend reconnects to
  the message broker, so clients can clear the degraded-state indicator.

---

## Version 1.6.10

### Changes (1.6.10)

- **API**: Added POST `/meetings/{meetingId}/decline` endpoint — allows the current user to decline
  an incoming meeting invitation. Returns 204 on success, 404 if the meeting is not found.
- **XMPP**: Backend now sends a `meetingStarted` stanza to the room when a one-to-one meeting
  starts, so clients can update the chat history accordingly.
- **XMPP**: Backend now sends a `meetingEnded` stanza to the room when a one-to-one meeting
  ends, so clients can update the chat history accordingly.
- **XMPP**: Backend now sends a `meetingDeclined` stanza to the room when a user declines a
  meeting invitation, so other participants are notified via the chat history.

---

## Version 1.6.7 (Released with Carbonio 26.3.0)

### Changes (1.6.7)

- **API**: Updated PUT `/rooms/{roomId}/clear` endpoint to clear all messages and attachments of
  a temporary room.

## Version 1.6.6 (Released with Carbonio 26.3.0)

### Changes (1.6.6)

- **API**: Added PUT `/meetings/${meetingId}/audio/iceRestart` endpoint
- **API**: Added PUT `/meetings/${meetingId}/video/iceRestart` endpoint

## Version 1.6.3 (Released with Carbonio 25.12.0)

### Changes (1.6.3)

- **API**: `meetings/${meetingId}/stop` endpoint also take care of removing non-moderators from the room
  when the meeting ends letting clients call only `meetings/${meetingId}/leave` for temporary rooms.

## Version 1.6.2 (Released with Carbonio 25.9.0)

### Changes (1.6.2)

- **WebSocket**: Renamed events' type

## Version 1.6.1 (Released with Carbonio 25.9.0)

### Changes (1.6.1)

- **API**: Added PUT `rooms/${roomId}/attachments` endpoint

## Version 1.6.0 (Released with Carbonio 25.9.0)

### Start versioning
