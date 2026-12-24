// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.metrics;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.data.type.RoomType;
import com.zextras.carbonio.chats.core.data.type.UserType;
import com.zextras.carbonio.chats.core.infrastructure.websocket.EventWebSocketSessions;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

@Singleton
public class ChatsMetrics {

  private static final String ROOMS_CREATED = "carbonio.wsc.room.creations";
  private static final String MESSAGES_SENT = "carbonio.wsc.messages.sent";
  private static final String MESSAGES_MODIFIED = "carbonio.wsc.messages.modified";
  private static final String REACTIONS = "carbonio.wsc.reactions";
  private static final String ATTACHMENTS_UPLOADED = "carbonio.wsc.attachments.uploaded";
  private static final String ATTACHMENTS_UPLOADED_BYTES =
      "carbonio.wsc.attachments.uploaded.bytes";
  private static final String ATTACHMENTS_DOWNLOADED = "carbonio.wsc.attachments.downloaded";
  private static final String MEETINGS_STARTED = "carbonio.wsc.meetings.started";
  private static final String MEETINGS_DURATION = "carbonio.wsc.meetings.duration";
  private static final String PARTICIPANTS_JOINED = "carbonio.wsc.meetings.participants.joined";
  private static final String WEBSOCKET_SESSIONS = "carbonio.wsc.websocket.sessions";
  private static final String WEBSOCKET_USERS = "carbonio.wsc.websocket.users";
  private static final String UNEXPECTED_EXCEPTIONS = "carbonio.unexpected.exceptions";

  private final MeterRegistry registry;
  private final Map<RoomType, Counter> roomsCreated;
  private final Map<MessageKind, Counter> messagesSent;
  private final Map<MessageOperation, Counter> messagesModified;
  private final Map<ReactionOperation, Counter> reactions;
  private final Counter attachmentsUploaded;
  private final Counter attachmentsUploadedBytes;
  private final Counter attachmentsDownloaded;
  private final Map<MeetingType, Counter> meetingsStarted;
  private final Map<MeetingType, Map<Boolean, Timer>> meetingsDuration;
  private final Map<UserType, Counter> participantsJoined;

  @Inject
  public ChatsMetrics(MeterRegistry registry, EventWebSocketSessions webSocketSessions) {
    this.registry = registry;
    roomsCreated =
        counters(registry, RoomType.class, ROOMS_CREATED, "type", "Rooms created through the API");
    messagesSent =
        counters(
            registry,
            MessageKind.class,
            MESSAGES_SENT,
            "kind",
            "Messages persisted, one per message; repeated sends with the same temporary id and"
                + " rejected messages are not counted");
    messagesModified =
        counters(
            registry,
            MessageOperation.class,
            MESSAGES_MODIFIED,
            "operation",
            "Messages edited or deleted");
    reactions =
        counters(
            registry,
            ReactionOperation.class,
            REACTIONS,
            "operation",
            "Reactions added, changed to another emoji or removed; a repeated identical reaction is"
                + " not counted");
    attachmentsUploaded =
        Counter.builder(ATTACHMENTS_UPLOADED)
            .description("Attachments uploaded, one per attachment message persisted")
            .register(registry);
    attachmentsUploadedBytes =
        Counter.builder(ATTACHMENTS_UPLOADED_BYTES)
            .description("Declared size of the attachments uploaded")
            .baseUnit("bytes")
            .register(registry);
    attachmentsDownloaded =
        Counter.builder(ATTACHMENTS_DOWNLOADED)
            .description("Attachment downloads whose content was fully written to the client")
            .register(registry);
    meetingsStarted =
        counters(
            registry,
            MeetingType.class,
            MEETINGS_STARTED,
            "type",
            "Meetings activated; starting an already active meeting is not counted");
    meetingsDuration = new EnumMap<>(MeetingType.class);
    for (MeetingType type : MeetingType.values()) {
      Map<Boolean, Timer> byRecorded = new HashMap<>();
      for (boolean recorded : new boolean[] {false, true}) {
        byRecorded.put(
            recorded,
            Timer.builder(MEETINGS_DURATION)
                .description(
                    "One sample per ended meeting session: count is the sessions ended, sum is the"
                        + " total meeting time; recorded is true when at least one recording was"
                        + " started during the session")
                .tag("type", label(type))
                .tag("recorded", Boolean.toString(recorded))
                .register(registry));
      }
      meetingsDuration.put(type, byRecorded);
    }
    participantsJoined =
        counters(
            registry,
            UserType.class,
            PARTICIPANTS_JOINED,
            "user_type",
            "Participants added to a meeting; a re-join from another device is not counted");

    Gauge.builder(WEBSOCKET_SESSIONS, webSocketSessions, EventWebSocketSessions::sessionCount)
        .description("WebSocket sessions currently open on this node")
        .strongReference(true)
        .register(registry);
    Gauge.builder(WEBSOCKET_USERS, webSocketSessions, EventWebSocketSessions::connectedUserCount)
        .description("Distinct users with at least one WebSocket session open on this node")
        .strongReference(true)
        .register(registry);
  }

  public void roomCreated(RoomType type) {
    roomsCreated.get(type).increment();
  }

  public void messageSent(MessageKind kind) {
    messagesSent.get(kind).increment();
  }

  public void messageModified(MessageOperation operation) {
    messagesModified.get(operation).increment();
  }

  public void reactionChanged(ReactionOperation operation) {
    reactions.get(operation).increment();
  }

  public void attachmentUploaded(long bytes) {
    attachmentsUploaded.increment();
    attachmentsUploadedBytes.increment(Math.max(0, bytes));
  }

  public void attachmentDownloaded() {
    attachmentsDownloaded.increment();
  }

  public void meetingStarted(MeetingType type) {
    meetingsStarted.get(type).increment();
  }

  public void meetingEnded(MeetingType type, boolean recorded, Duration duration) {
    meetingsDuration
        .get(type)
        .get(recorded)
        .record(duration.isNegative() ? Duration.ZERO : duration);
  }

  public void participantJoined(UserType userType) {
    participantsJoined
        .get(UserType.GUEST.equals(userType) ? UserType.GUEST : UserType.INTERNAL)
        .increment();
  }

  public void unexpectedException(String call, Throwable exception) {
    String name = exception.getClass().getSimpleName();
    Counter.builder(UNEXPECTED_EXCEPTIONS)
        .description(
            "Exceptions nobody handled, counted where the service turns them into a server error,"
                + " by the call that caused them")
        .tag("api", "rest")
        .tag("call", call)
        .tag("exception", name.isEmpty() ? exception.getClass().getName() : name)
        .register(registry)
        .increment();
  }

  public static String label(Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }

  private static <E extends Enum<E>> Map<E, Counter> counters(
      MeterRegistry registry, Class<E> type, String name, String tag, String description) {
    Map<E, Counter> counters = new EnumMap<>(type);
    for (E value : type.getEnumConstants()) {
      counters.put(
          value,
          Counter.builder(name).description(description).tag(tag, label(value)).register(registry));
    }
    return counters;
  }
}
