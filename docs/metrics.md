# Metrics

The service records its usage and the health of its libraries with [Micrometer](https://micrometer.io). Every meter is
registered on one `MeterRegistry` singleton that is a `CompositeMeterRegistry`. In CE the composite has no child
registry, so the instrumentation is inert: every meter is a no-op and nothing is exported, scraped or pushed. A module
that wants to export adds child registries to the `Set<MeterRegistry>` multibinder installed by `MetricsModule`, and the
meters start to report without any other change. Export and the database-wide usage gauges are provided by Advanced.

Package: `com.zextras.carbonio.chats.core.metrics`.

| Class | Role |
|---|---|
| `MetricsModule` | Installed by `CoreModule`. Binds the child-registry set, the composite `MeterRegistry` and `ChatsMetrics`. |
| `ChatsMetrics` | Counters (called from the services and from the generic exception mapper) and the in-process WebSocket gauges. The counters with a fixed set of labels are registered at 0 at startup; the unexpected exceptions counter appears at its first occurrence. |

## How to read the meters

- **Counters** are per node and only grow while the node runs. Use `sum(increase(<name>_total[1h]))` across the nodes of
  one installation.
- **In-process gauges** (`carbonio_wsc_websocket_*`) describe one node. Use `sum(...)` across nodes.
- Names below are Micrometer names. A Prometheus registry turns dots into underscores, appends `_total` to counters and
  the base unit (`_bytes`, `_seconds`) to the name.

## Counters

A counter is incremented only after the operation succeeded and its transaction returned. Validation failures,
rejections, repeated requests that change nothing and rolled-back operations are not counted.

| Meter | Labels | Counts |
|---|---|---|
| `carbonio.wsc.room.creations` | `type`: `group`, `one_to_one`, `temporary` | Rooms created through the API. |
| `carbonio.wsc.messages.sent` | `kind`: `text`, `reply`, `attachment`, `forwarded` | Messages persisted, one per message. Precedence when several apply: `forwarded`, `attachment`, `reply`, `text`. A resend with a `tempId` that was already stored returns the first message and is not counted. A bulk forward counts one per forwarded message, also when a later one fails. |
| `carbonio.wsc.messages.modified` | `operation`: `edit`, `delete` | Messages edited or deleted. An edit with unchanged text is still an edit. |
| `carbonio.wsc.reactions` | `operation`: `add`, `change`, `remove` | A first reaction, a reaction replaced by another emoji, a reaction removed. Setting the same emoji again is not counted. The emoji is never a label. |
| `carbonio.wsc.attachments.uploaded` | none | Attachment uploads, one per attachment message persisted. |
| `carbonio.wsc.attachments.uploaded.bytes` (base unit bytes) | none | Declared size of those uploads (the length announced by the client, the value stored in the file metadata). |
| `carbonio.wsc.attachments.downloaded` | none | Attachment downloads whose content was completely written to the client. An aborted or failed transfer is not counted; room pictures are not attachments. |
| `carbonio.wsc.meetings.started` | `type`: `permanent`, `scheduled` | Meetings activated. A start is counted only when its update changed the meeting from inactive to active, so a start that lost a race with a concurrent start of the same meeting is not counted. |
| `carbonio.wsc.meetings.duration` (Timer, exported as `carbonio_wsc_meetings_duration_seconds_{count,sum,max}`) | `type`: `permanent`, `scheduled`; `recorded`: `true`, `false` | One sample per ended meeting session: `count` is the number of sessions ended, `sum` is the total meeting time, each sample is the time between the session start and its end. `recorded` is `true` when at least one recording was started during that session (always `false` in the CE build, which has no recordings). Every session end is counted once: an explicit stop, the last participant leaving (also kicked or disconnected), the decline of a one-to-one meeting with one participant, and the deletion of an active meeting (also through room deletion). The end is a conditional update (`WHERE active = true`), so concurrent stops count once; stopping or deleting an inactive meeting is not counted. Sessions left active by a crash are never counted, so `started - ended` approximates the meetings in progress only roughly. |
| `carbonio.wsc.meetings.participants.joined` | `user_type`: `internal`, `guest` | Participants added to a meeting. A participant who joins again from another device is not counted. |

### Unexpected exceptions

| Meter | Labels | Counts |
|---|---|---|
| `carbonio.unexpected.exceptions` | `api`: always `rest`; `call`: the HTTP method and the route template; `exception`: the exception class | Exceptions that reached `DefaultExceptionHandler`, the mapper that turns any exception nobody handled into a `500`. One count per failed request, recorded where the 500 is produced. |

- `call` is the bounded method (`GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `HEAD`, `OPTIONS`, anything else `UNKNOWN`), a
  space and the JAX-RS path template, the same template as the `uri` label of `http.server.requests`, for example
  `POST /meetings/{meetingId}/join`. When no resource method was matched the value is `UNKNOWN`.
- `exception` is the simple class name, or the fully qualified name when the class has no simple name (anonymous). The
  message and the stack trace are never exported; the stack trace is in the service log.
- Expected failures never reach this mapper and are not counted: `ChatsHttpException` (not found, forbidden, conflict,
  bad request and the other mapped statuses, including `InternalErrorException`), bean validation errors, JSON parsing
  errors and client errors raised by the framework (404 for an unknown path, 405, 415).
- The series for a `call` and `exception` is created at the first occurrence, so there is nothing to alert on before
  it. It is the only counter that is not registered at 0.

Not provided: a counter of audio, video or screen streams started. The initial audio and video flags sent when joining are
forwarded to the video server and never persisted, so the participant flags in the database can differ from the real
state; counting their later changes would miss streams that were on at join time and could count a stream twice after a
mute that was skipped. The video server's own publish event can repeat on a reconnection. None of the sources is exact,
so none is exported.

## In-process gauges

Read on every scrape, not cached.

| Meter | Meaning |
|---|---|
| `carbonio.wsc.websocket.sessions` | WebSocket sessions currently open on this node. |
| `carbonio.wsc.websocket.users` | Distinct users with at least one WebSocket session open on this node. |

## Library meters

Two libraries are given the registry where they are built, so they report as soon as a child registry exists:

- HikariCP (`ws-collaboration-db-pool`): `hikaricp.connections*`, `hikaricp.connections.acquire|usage|creation`,
  `hikaricp.connections.timeout`, tagged by `pool`.
- RabbitMQ client: `rabbitmq.connections`, `rabbitmq.channels`, `rabbitmq.published`, `rabbitmq.consumed`,
  `rabbitmq.acknowledged`, `rabbitmq.rejected` and the related meters.
