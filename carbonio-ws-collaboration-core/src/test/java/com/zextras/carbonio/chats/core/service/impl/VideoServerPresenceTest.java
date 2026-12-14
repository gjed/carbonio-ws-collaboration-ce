// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.exception.VideoServerUnreachableException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerService;
import com.zextras.carbonio.chats.core.repository.MeetingRepository;
import com.zextras.carbonio.chats.core.service.ParticipantService;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@UnitTest
class VideoServerPresenceTest {

  private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");
  private static final String MEETING = "3a7f5a0e-1a2b-4c3d-8e9f-001122334455";
  private static final String ROOM = "5c1d2e3f-4a5b-4c6d-8e7f-00000000aaaa";
  private static final String USER = "9b2e1f30-0000-4000-8000-000000000001";
  private static final String OTHER_USER = "9b2e1f30-0000-4000-8000-000000000002";

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final MeetingRepository meetingRepository = mock(MeetingRepository.class);
  private final ParticipantService participantService = mock(ParticipantService.class);
  private final VideoServerService videoServerService = mock(VideoServerService.class);
  private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
  private final Meeting meeting =
      Meeting.create().id(MEETING).active(true).sessionRoom(ROOM);
  private Instant now = NOW;
  private final VideoServerPresence presence;

  VideoServerPresenceTest() {
    meeting.participants(
        List.of(Participant.create(meeting, USER), Participant.create(meeting, OTHER_USER)));
    when(meetingRepository.getBySessionRoom(ROOM)).thenReturn(Optional.of(meeting));
    when(meetingRepository.getActive()).thenReturn(List.of(meeting));
    Clock clock =
        new Clock() {
          @Override
          public ZoneId getZone() {
            return ZoneOffset.UTC;
          }

          @Override
          public Clock withZone(ZoneId zone) {
            return this;
          }

          @Override
          public Instant instant() {
            return now;
          }
        };
    presence =
        new VideoServerPresence(
            meetingRepository, participantService, videoServerService, clock, scheduler);
  }

  private JsonNode webhook(String event, String room, String identity) throws Exception {
    return objectMapper.readTree(
        "{\"event\":\""
            + event
            + "\",\"room\":{\"sid\":\"RM_1\",\"name\":\""
            + room
            + "\"},\"participant\":{\"sid\":\"PA_left\",\"identity\":\""
            + identity
            + "\",\"state\":\"DISCONNECTED\",\"joinedAt\":\"1797242340\","
            + "\"joinedAtMs\":\"1797242340250\"},\"id\":\"EV_1\",\"createdAt\":\"1797242400\"}");
  }

  @Nested
  class ParticipantLeft {

    @Test
    void removesTheParticipant_unlessTheyJoinedTheMeetingAfterThatConnection() throws Exception {
      when(participantService.removeDisconnectedParticipant(any(), anyString(), any()))
          .thenReturn(true);

      assertTrue(presence.onWebhook(webhook("participant_left", ROOM, USER)));

      verify(participantService)
          .removeDisconnectedParticipant(
              meeting, USER, OffsetDateTime.parse("2026-12-14T09:59:00.250Z"));
    }

    @Test
    void connectionAborted_isALeaveToo() throws Exception {
      assertTrue(presence.onWebhook(webhook("participant_connection_aborted", ROOM, USER)));

      verify(participantService)
          .removeDisconnectedParticipant(
              meeting, USER, OffsetDateTime.parse("2026-12-14T09:59:00.250Z"));
    }

    @Test
    void identityConnectedAgain_isKept() throws Exception {
      when(videoServerService.isConnectedAgain(MEETING, USER, "PA_left")).thenReturn(true);

      assertTrue(presence.onWebhook(webhook("participant_left", ROOM, USER)));

      verifyNoInteractions(participantService);
    }

    @Test
    void unknownOrOldRoom_isIgnored() throws Exception {
      when(meetingRepository.getBySessionRoom("old-room")).thenReturn(Optional.empty());

      assertTrue(presence.onWebhook(webhook("participant_left", "old-room", USER)));

      verifyNoInteractions(participantService, videoServerService);
    }

    @Test
    void roomOfAStoppedMeeting_isIgnored() throws Exception {
      meeting.active(false);

      assertTrue(presence.onWebhook(webhook("participant_left", ROOM, USER)));

      verifyNoInteractions(participantService, videoServerService);
    }

    @Test
    void identityThatIsNotAParticipant_isIgnored() throws Exception {
      assertTrue(presence.onWebhook(webhook("participant_left", ROOM, "carbonio-recorder")));

      verifyNoInteractions(participantService, videoServerService);
    }

    @Test
    void videoServerThatCannotTellWhetherTheIdentityIsBack_asksForTheWebhookAgain()
        throws Exception {
      when(videoServerService.isConnectedAgain(MEETING, USER, "PA_left"))
          .thenThrow(new VideoServerUnreachableException("down"));

      assertFalse(presence.onWebhook(webhook("participant_left", ROOM, USER)));

      verifyNoInteractions(participantService);
    }

    @Test
    void otherEvents_changeNothing() throws Exception {
      assertTrue(presence.onWebhook(webhook("track_published", ROOM, USER)));
      assertTrue(presence.onWebhook(objectMapper.readTree("{\"event\":\"egress_ended\"}")));

      verifyNoInteractions(participantService, videoServerService);
    }
  }

  @Nested
  class Reconciliation {

    @Test
    void participantNeverSeenConnected_isRemovedOnceAbsentForTheLimit_sinceFirstSeenAbsent() {
      when(videoServerService.getConnectedIdentities(MEETING))
          .thenReturn(Optional.of(Set.of(OTHER_USER)));

      presence.reconcile();
      now = NOW.plusSeconds(40);
      presence.reconcile();
      verify(participantService, never()).removeDisconnectedParticipant(any(), any(), any());

      now = NOW.plusSeconds(60);
      presence.reconcile();
      verify(participantService)
          .removeDisconnectedParticipant(meeting, USER, NOW.atOffset(ZoneOffset.UTC));
      verify(participantService, never())
          .removeDisconnectedParticipant(any(), eq(OTHER_USER), any());
    }

    @Test
    void participantSeenAgainWithinTheLimit_startsOver() {
      when(videoServerService.getConnectedIdentities(MEETING))
          .thenReturn(Optional.of(Set.of()))
          .thenReturn(Optional.of(Set.of(USER, OTHER_USER)))
          .thenReturn(Optional.of(Set.of()));

      presence.reconcile();
      now = NOW.plusSeconds(30);
      presence.reconcile();
      now = NOW.plusSeconds(70);
      presence.reconcile();

      verify(participantService, never()).removeDisconnectedParticipant(any(), any(), any());
    }

    @Test
    void joinedWebhook_startsTheAbsenceOver() throws Exception {
      when(videoServerService.getConnectedIdentities(MEETING))
          .thenReturn(Optional.of(Set.of(OTHER_USER)));
      presence.reconcile();

      now = NOW.plusSeconds(30);
      presence.onWebhook(webhook("participant_joined", ROOM, USER));
      when(videoServerService.getConnectedIdentities(MEETING))
          .thenReturn(Optional.of(Set.of(OTHER_USER)));
      now = NOW.plusSeconds(60);
      presence.reconcile();

      verify(participantService, never()).removeDisconnectedParticipant(any(), any(), any());
    }

    @Test
    void videoServerThatCannotTell_removesNobody() {
      when(videoServerService.getConnectedIdentities(MEETING)).thenReturn(Optional.empty());

      presence.reconcile();
      now = NOW.plusSeconds(600);
      presence.reconcile();

      verifyNoInteractions(participantService);
    }

    @Test
    void finishedRoom_startsTheAbsenceAtOnce() throws Exception {
      when(videoServerService.getConnectedIdentities(MEETING)).thenReturn(Optional.of(Set.of()));

      presence.onWebhook(webhook("room_finished", ROOM, ""));
      now = NOW.plusSeconds(60);
      presence.reconcile();

      verify(participantService)
          .removeDisconnectedParticipant(meeting, USER, NOW.atOffset(ZoneOffset.UTC));
      verify(participantService)
          .removeDisconnectedParticipant(meeting, OTHER_USER, NOW.atOffset(ZoneOffset.UTC));
    }

    @Test
    void failingMeeting_doesNotStopTheJob() {
      when(meetingRepository.getActive()).thenThrow(new IllegalStateException("db down"));

      presence.reconcile();

      verifyNoInteractions(participantService);
    }
  }
}
