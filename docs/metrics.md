# Metrics

The service records its usage and the health of its libraries with [Micrometer](https://micrometer.io). Every meter is
registered on one `MeterRegistry` singleton that is a `CompositeMeterRegistry`. Out of the box the composite has no
child registry, so every meter is a no-op and nothing is exported, scraped or pushed. A module that wants to export adds
child registries to the `Set<MeterRegistry>` multibinder installed by `MetricsModule`, and the meters start to report
without any other change.

Package: `com.zextras.carbonio.chats.core.metrics`.

| Class | Role |
|---|---|
| `MetricsModule` | Installed by `CoreModule`. Binds the child-registry set, the composite `MeterRegistry`, `UsageRefreshInterval` (default 1 h), the `UsageMetrics` set and the classes below. |
| `ChatsMetrics` | Counters (called from the services) and the in-process WebSocket gauges. Every label combination is registered at 0 at startup. |
| `ChatsUsageGauges` | Declares the database-wide gauges. Queries live in `UsageStatsRepository` (Ebean). |
| `UsageGaugeRefresher` | Runs the gauge queries in the background and keeps the last value. `start()` and `stop()` are not called anywhere by the CE boot: whoever exports the meters starts it. |
| `UsageRefreshInterval` | `Duration get()`, read each time the refresher schedules its next full run. Bind it with `OptionalBinder` to change the 1 h default; a change applies from the next scheduling, without a restart. |

## How to read the meters

- **Counters** are per node and only grow while the node runs. Use `sum(increase(<name>_total[1h]))` across the nodes of
  one installation.
- **Usage gauges** (`carbonio_usage_wsc_*`) describe the whole database, so every node reports the same value. Use
  `max(...)` across nodes, never `sum`.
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
| `carbonio.wsc.meetings.started` | `type`: `permanent`, `scheduled` | Meetings activated. Starting a meeting that is already active is not counted. |
| `carbonio.wsc.meetings.participants.joined` | `user_type`: `internal`, `guest` | Participants added to a meeting. A participant who joins again from another device is not counted. |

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

## Usage gauges

Recomputed in the background by `UsageGaugeRefresher`, by default every hour, and not on a scrape. The first run starts
as soon as the refresher starts; a gauge that has never been computed is absent. When a query fails the last value is
kept, `carbonio.usage.refresh.errors{metric}` is incremented and gauges that never succeeded are retried after 30 s,
doubling up to the refresh interval. Each query runs in its own short read-only transaction.

| Meter | Labels | Meaning |
|---|---|---|
| `carbonio.usage.wsc.rooms` | `type`: `group`, `one_to_one`, `temporary` | Rooms stored now. Temporary rooms are kept after their meeting ends. Rooms imported from 1.x are included. |
| `carbonio.usage.wsc.memberships` | `type`: `group`, `one_to_one`, `temporary` | Room memberships by room type, guests included. |
| `carbonio.usage.wsc.member.users` | none | Distinct non-guest users that belong to at least one room. |
| `carbonio.usage.wsc.active.users.last30d` | none | Distinct senders of any message created in the last 30 days (rolling window), guests included. Reactions and reading do not make a user active. |
| `carbonio.usage.wsc.messages` | `kind`: `text`, `reply`, `attachment`, `forwarded`, `deleted` | Messages stored now, each in exactly one kind with precedence `deleted`, `forwarded`, `attachment`, `reply`, `text`. Imported history is included. The value can decrease: deleting a room or purging a temporary room removes its messages for good. |
| `carbonio.usage.wsc.attachments` | none | Attachment files stored. Room pictures are excluded. |
| `carbonio.usage.wsc.attachments.bytes` (base unit bytes) | none | Sum of the declared sizes of those files. |
| `carbonio.usage.wsc.meetings` | `type`: `permanent`, `scheduled` | Meeting objects stored: one per room that ever had a meeting, not meeting sessions. Sessions come from `carbonio.wsc.meetings.started`. |
| `carbonio.usage.refresh.errors` | `metric` | Failed refreshes of that usage gauge. |
| `carbonio.usage.refresh.last.success.timestamp` (base unit seconds) | `metric` | Unix time of the last successful refresh of that usage gauge, `0` before the first. |

Cost: the two scans of the message table dominate. On a synthetic database of 3 million messages a full refresh took
about 3 s per node and per refresh. The distinct-senders query is served by the index
`MESSAGE_CREATED_AT_SENDER_IDX` (`CREATED_AT` with `SENDER_ID` included, migration `V2_0_3`), so its cost follows the
30-day window and not the table size.

## Library meters

Two libraries are given the registry where they are built, so they report as soon as a child registry exists:

- HikariCP (`ws-collaboration-db-pool`): `hikaricp.connections*`, `hikaricp.connections.acquire|usage|creation`,
  `hikaricp.connections.timeout`, tagged by `pool`.
- RabbitMQ client: `rabbitmq.connections`, `rabbitmq.channels`, `rabbitmq.published`, `rabbitmq.consumed`,
  `rabbitmq.acknowledged`, `rabbitmq.rejected` and the related meters.
