// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.data.type.RoomType;
import com.zextras.carbonio.chats.core.data.type.UserType;
import com.zextras.carbonio.chats.core.infrastructure.websocket.EventWebSocketSessions;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@UnitTest
class ChatsMetricsTest {

  private MeterRegistry registry;
  private EventWebSocketSessions sessions;
  private ChatsMetrics metrics;

  @BeforeEach
  void setUp() {
    registry = new SimpleMeterRegistry();
    sessions = mock(EventWebSocketSessions.class);
    metrics = new ChatsMetrics(registry, sessions);
  }

  private double count(String name, String tag, String value) {
    return registry.get(name).tag(tag, value).counter().count();
  }

  @Test
  void everyLabelCombinationIsPreregisteredAtZero() {
    for (RoomType type : RoomType.values()) {
      assertEquals(0.0, count("carbonio.wsc.room.creations", "type", ChatsMetrics.label(type)));
    }
    for (MessageKind kind : MessageKind.values()) {
      assertEquals(0.0, count("carbonio.wsc.messages.sent", "kind", ChatsMetrics.label(kind)));
    }
    for (MessageOperation operation : MessageOperation.values()) {
      assertEquals(
          0.0, count("carbonio.wsc.messages.modified", "operation", ChatsMetrics.label(operation)));
    }
    for (ReactionOperation operation : ReactionOperation.values()) {
      assertEquals(
          0.0, count("carbonio.wsc.reactions", "operation", ChatsMetrics.label(operation)));
    }
    for (MeetingType type : MeetingType.values()) {
      assertEquals(0.0, count("carbonio.wsc.meetings.started", "type", ChatsMetrics.label(type)));
    }
    for (MeetingType type : MeetingType.values()) {
      for (String recorded : new String[] {"true", "false"}) {
        assertEquals(
            0L,
            registry
                .get("carbonio.wsc.meetings.duration")
                .tag("type", ChatsMetrics.label(type))
                .tag("recorded", recorded)
                .timer()
                .count());
      }
    }
    for (UserType type : UserType.values()) {
      assertEquals(
          0.0,
          count(
              "carbonio.wsc.meetings.participants.joined", "user_type", ChatsMetrics.label(type)));
    }
    assertEquals(0.0, registry.get("carbonio.wsc.attachments.uploaded").counter().count());
    assertEquals(0.0, registry.get("carbonio.wsc.attachments.uploaded.bytes").counter().count());
    assertEquals(0.0, registry.get("carbonio.wsc.attachments.downloaded").counter().count());
  }

  @Test
  void labelsAreTheLowerCasedEnumNames() {
    assertEquals("one_to_one", ChatsMetrics.label(RoomType.ONE_TO_ONE));
    assertEquals("forwarded", ChatsMetrics.label(MessageKind.FORWARDED));
    assertEquals("internal", ChatsMetrics.label(UserType.INTERNAL));
  }

  @Test
  void eachEventIncrementsOnlyItsOwnSeries() {
    metrics.roomCreated(RoomType.TEMPORARY);
    metrics.messageSent(MessageKind.REPLY);
    metrics.messageModified(MessageOperation.DELETE);
    metrics.reactionChanged(ReactionOperation.CHANGE);
    metrics.meetingStarted(MeetingType.SCHEDULED);
    metrics.participantJoined(UserType.GUEST);
    metrics.attachmentDownloaded();

    assertEquals(1.0, count("carbonio.wsc.room.creations", "type", "temporary"));
    assertEquals(0.0, count("carbonio.wsc.room.creations", "type", "group"));
    assertEquals(1.0, count("carbonio.wsc.messages.sent", "kind", "reply"));
    assertEquals(1.0, count("carbonio.wsc.messages.modified", "operation", "delete"));
    assertEquals(1.0, count("carbonio.wsc.reactions", "operation", "change"));
    assertEquals(1.0, count("carbonio.wsc.meetings.started", "type", "scheduled"));
    assertEquals(1.0, count("carbonio.wsc.meetings.participants.joined", "user_type", "guest"));
    assertEquals(1.0, registry.get("carbonio.wsc.attachments.downloaded").counter().count());
  }

  @Test
  void anAttachmentUploadCountsOneUploadAndItsBytes() {
    metrics.attachmentUploaded(1500);
    metrics.attachmentUploaded(500);

    assertEquals(2.0, registry.get("carbonio.wsc.attachments.uploaded").counter().count());
    Meter bytes = registry.get("carbonio.wsc.attachments.uploaded.bytes").counter();
    assertEquals(2000.0, ((io.micrometer.core.instrument.Counter) bytes).count());
    assertEquals("bytes", bytes.getId().getBaseUnit());
  }

  @Test
  void aMissingUserTypeCountsAsInternal() {
    metrics.participantJoined(null);

    assertEquals(1.0, count("carbonio.wsc.meetings.participants.joined", "user_type", "internal"));
  }

  @Test
  void webSocketGaugesReadTheSessionsOnEveryScrape() {
    when(sessions.sessionCount()).thenReturn(3);
    when(sessions.connectedUserCount()).thenReturn(2);

    assertEquals(3.0, registry.get("carbonio.wsc.websocket.sessions").gauge().value());
    assertEquals(2.0, registry.get("carbonio.wsc.websocket.users").gauge().value());

    when(sessions.sessionCount()).thenReturn(5);
    assertEquals(5.0, registry.get("carbonio.wsc.websocket.sessions").gauge().value());
    assertNotNull(registry.find("carbonio.wsc.websocket.users").gauge());
  }

  @Test
  void anUnexpectedExceptionIsCountedPerCallAndSimpleClassName() {
    metrics.unexpectedException("POST /meetings/{meetingId}/join", new NullPointerException("x"));
    metrics.unexpectedException("POST /meetings/{meetingId}/join", new NullPointerException("y"));
    metrics.unexpectedException("UNKNOWN", new IllegalStateException());

    assertEquals(
        2.0,
        registry
            .get("carbonio.unexpected.exceptions")
            .tags(
                "api",
                "rest",
                "call",
                "POST /meetings/{meetingId}/join",
                "exception",
                "NullPointerException")
            .counter()
            .count());
    assertEquals(
        1.0,
        registry
            .get("carbonio.unexpected.exceptions")
            .tags("api", "rest", "call", "UNKNOWN", "exception", "IllegalStateException")
            .counter()
            .count());
  }

  @Test
  void anAnonymousExceptionIsCountedWithItsQualifiedName() {
    Exception anonymous = new Exception() {};

    metrics.unexpectedException("GET /rooms", anonymous);

    assertEquals(
        1.0,
        registry
            .get("carbonio.unexpected.exceptions")
            .tag("exception", anonymous.getClass().getName())
            .counter()
            .count());
  }

  @Test
  void noUnexpectedExceptionSeriesExistsBeforeTheFirstOccurrence() {
    assertEquals(0, registry.find("carbonio.unexpected.exceptions").counters().size());
  }

  @Test
  void meetingEndedRecordsOnlyItsOwnSeriesAndClampsNegativeDurations() {
    metrics.meetingEnded(MeetingType.SCHEDULED, true, Duration.ofSeconds(90));
    metrics.meetingEnded(MeetingType.SCHEDULED, true, Duration.ofSeconds(-5));

    Timer timer =
        registry
            .get("carbonio.wsc.meetings.duration")
            .tag("type", "scheduled")
            .tag("recorded", "true")
            .timer();
    assertEquals(2, timer.count());
    assertEquals(90.0, timer.totalTime(TimeUnit.SECONDS));
    assertEquals(
        0L,
        registry
            .get("carbonio.wsc.meetings.duration")
            .tag("type", "scheduled")
            .tag("recorded", "false")
            .timer()
            .count());
    assertEquals(
        0L,
        registry
            .get("carbonio.wsc.meetings.duration")
            .tag("type", "permanent")
            .tag("recorded", "true")
            .timer()
            .count());
  }
}
