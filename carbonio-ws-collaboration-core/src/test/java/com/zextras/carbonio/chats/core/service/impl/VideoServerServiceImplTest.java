// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.exception.VideoServerUnreachableException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerClient;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConfig;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConnection;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerMonitor;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerParticipant;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerParticipant.Track;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.impl.LiveKitAccessTokens;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.impl.VideoServerServiceImpl;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.repository.MeetingRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;

@UnitTest
class VideoServerServiceImplTest {

  private static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");
  private static final String MEETING = "3a7f5a0e-1a2b-4c3d-8e9f-001122334455";
  private static final String ROOM = "5c1d2e3f-4a5b-4c6d-8e7f-00000000aaaa";
  private static final String USER = "9b2e1f30-0000-4000-8000-000000000001";
  private static final String OTHER_USER = "9b2e1f30-0000-4000-8000-000000000002";
  private static final Instant CUTOFF = NOW.plusSeconds(1);

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final VideoServerClient meetingNode = mock(VideoServerClient.class, "meetingNode");
  private final VideoServerClient newNode = mock(VideoServerClient.class, "newNode");
  private final VideoServerClient injectedClient = mock(VideoServerClient.class, "injected");
  private final VideoServerMonitor monitor = mock(VideoServerMonitor.class);
  private final MeetingRepository meetingRepository = mock(MeetingRepository.class);
  private final List<String> hooks = new ArrayList<>();
  private Optional<VideoServerClient> nodeOfTheMeeting = Optional.of(meetingNode);
  private Instant now = NOW;
  private final VideoServerServiceImpl service;

  VideoServerServiceImplTest() {
    VideoServerConfig config = mock(VideoServerConfig.class);
    when(config.getApiKey()).thenReturn(Optional.of("fixture-key"));
    when(config.getApiSecret()).thenReturn(Optional.of("fixture-secret"));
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
    meetingState(true, ROOM);
    service =
        new VideoServerServiceImpl(
            injectedClient,
            monitor,
            new LiveKitAccessTokens(config, objectMapper, clock),
            meetingRepository,
            objectMapper,
            clock) {
          @Override
          protected Optional<VideoServerClient> clientOf(String meetingId) {
            return nodeOfTheMeeting;
          }

          @Override
          protected VideoServerClient clientForNewMeeting(String meetingId) {
            hooks.add("clientForNewMeeting");
            return newNode;
          }

          @Override
          protected void afterMeetingStarted(String meetingId, VideoServerClient client) {
            hooks.add("afterMeetingStarted:" + client);
          }

          @Override
          protected void afterMeetingStopped(String meetingId) {
            hooks.add("afterMeetingStopped");
          }
        };
  }

  private void meetingState(boolean active, String sessionRoom) {
    when(meetingRepository.getById(MEETING))
        .thenReturn(
            Optional.of(Meeting.create().id(MEETING).active(active).sessionRoom(sessionRoom)));
  }

  private static ListAppender<ILoggingEvent> captureLogs() {
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(ChatsLogger.class)).addAppender(logs);
    return logs;
  }

  private static void stopCapturing(ListAppender<ILoggingEvent> logs) {
    ((Logger) LoggerFactory.getLogger(ChatsLogger.class)).detachAppender(logs);
  }

  @Nested
  class MeetingScopedCalls {

    @AfterEach
    void neverUseTheInjectedClient() {
      verifyNoInteractions(injectedClient);
    }

    @Nested
    class StartMeeting {

      @Test
      void createsTheSessionRoomOnTheMeetingNode_withTheMeetingIdInItsMetadata() {
        service.startMeeting(MEETING, ROOM);

        verify(meetingNode).createRoom(ROOM, "{\"meetingId\":\"" + MEETING + "\"}");
        assertEquals(List.of("afterMeetingStarted:meetingNode"), hooks);
      }

      @Test
      void meetingWithoutANode_isOpenedOnANewNode() {
        nodeOfTheMeeting = Optional.empty();

        service.startMeeting(MEETING, ROOM);

        verify(newNode).createRoom(ROOM, "{\"meetingId\":\"" + MEETING + "\"}");
        assertEquals(List.of("clientForNewMeeting", "afterMeetingStarted:newNode"), hooks);
      }

      @Test
      void failingRoomCreation_failsTheStart() {
        doThrow(new VideoServerUnreachableException("down"))
            .when(meetingNode)
            .createRoom(eq(ROOM), any());

        assertThrows(VideoServerException.class, () -> service.startMeeting(MEETING, ROOM));
        assertTrue(hooks.isEmpty());
      }
    }

    @Nested
    class StopMeeting {

      @Test
      void deletesTheSessionRoomAtOnce_thenForgetsTheNode_revokingNoTokens() {
        meetingState(false, null);
        when(meetingNode.deleteRoom(ROOM)).thenReturn(true);

        service.stopMeeting(MEETING, ROOM);

        verify(meetingNode).deleteRoom(ROOM);
        verifyNoMoreInteractions(meetingNode);
        assertEquals(List.of("afterMeetingStopped"), hooks);
      }

      @Test
      void meetingStartedBeforeSessionRooms_deletesTheRoomNamedAfterTheMeeting() {
        service.stopMeeting(MEETING, null);

        verify(meetingNode).deleteRoom(MEETING);
        verifyNoMoreInteractions(meetingNode);
      }

      @Test
      void meetingDeletedMeanwhile_stillDeletesTheRoomItWasGiven() {
        when(meetingRepository.getById(MEETING)).thenReturn(Optional.empty());

        service.stopMeeting(MEETING, ROOM);

        verify(meetingNode).deleteRoom(ROOM);
      }

      @Test
      void roomAlreadyGone_isNotAnError() {
        when(meetingNode.deleteRoom(ROOM)).thenReturn(false);

        assertDoesNotThrow(() -> service.stopMeeting(MEETING, ROOM));
        assertEquals(List.of("afterMeetingStopped"), hooks);
      }

      @Test
      void unreachableNode_neverFailsTheStop() {
        doThrow(new VideoServerUnreachableException("down")).when(meetingNode).deleteRoom(ROOM);

        assertDoesNotThrow(() -> service.stopMeeting(MEETING, ROOM));
        assertEquals(List.of("afterMeetingStopped"), hooks);
      }

      @Test
      void rejectedDeletion_neverFailsTheStop_andIsLoggedWithItsCode() {
        doThrow(
                new VideoServerException(
                    "Videoserver DeleteRoom failed with status 403 (permission_denied): no"))
            .when(meetingNode)
            .deleteRoom(ROOM);
        ListAppender<ILoggingEvent> logs = captureLogs();
        try {
          assertDoesNotThrow(() -> service.stopMeeting(MEETING, ROOM));
        } finally {
          stopCapturing(logs);
        }

        ILoggingEvent log = logs.list.getLast();
        assertEquals(Level.WARN, log.getLevel());
        assertEquals(
            "Deletion of videoserver room "
                + ROOM
                + " failed: Videoserver DeleteRoom failed with status 403 (permission_denied): no",
            log.getFormattedMessage());
        assertEquals(List.of("afterMeetingStopped"), hooks);
      }

      @Test
      void meetingWithoutANode_onlyForgetsIt() {
        nodeOfTheMeeting = Optional.empty();

        service.stopMeeting(MEETING, ROOM);

        verifyNoInteractions(meetingNode, newNode);
        assertEquals(List.of("afterMeetingStopped"), hooks);
      }
    }

    @Nested
    class GetConnection {

      @Test
      void ensuresTheSessionRoomWithoutTouchingItsMetadata_andReturnsAToken() throws Exception {
        VideoServerConnection connection = service.getConnection(USER, MEETING);

        verify(meetingNode).createRoom(ROOM, null);
        assertEquals("/services/videoserver", connection.path());
        JsonNode claims =
            objectMapper.readTree(
                Base64.getUrlDecoder().decode(connection.token().split("\\.")[1]));
        assertEquals(USER, claims.get("sub").asText());
        assertEquals(ROOM, claims.get("video").get("room").asText());
        assertTrue(claims.get("video").get("roomJoin").asBoolean());
        assertTrue(hooks.isEmpty());
      }

      @Test
      void meetingWithoutASessionRoom_givesNoToken_andPicksNoRoom() {
        meetingState(true, null);

        VideoServerException error =
            assertThrows(VideoServerException.class, () -> service.getConnection(USER, MEETING));

        assertEquals("The meeting " + MEETING + " has no videoserver room", error.getDebugInfo());
        verifyNoInteractions(meetingNode, newNode);
      }

      @Test
      void inactiveMeeting_givesNoToken() {
        meetingState(false, ROOM);

        assertThrows(VideoServerException.class, () -> service.getConnection(USER, MEETING));
        verifyNoInteractions(meetingNode, newNode);
      }

      @Test
      void meetingWithoutANode_givesNoToken_andPicksNoNode() {
        nodeOfTheMeeting = Optional.empty();

        assertThrows(VideoServerException.class, () -> service.getConnection(USER, MEETING));

        verifyNoInteractions(meetingNode, newNode);
        assertTrue(hooks.isEmpty());
      }

      @Test
      void roomThatCannotBeOpened_givesNoToken() {
        doThrow(new VideoServerException("rejected")).when(meetingNode).createRoom(ROOM, null);

        assertThrows(VideoServerException.class, () -> service.getConnection(USER, MEETING));
      }
    }

    @Nested
    class DestroyMeetingParticipant {

      @Test
      void removesTheParticipantFromTheSessionRoom_revokingTokensIssuedBeforeNow() {
        service.destroyMeetingParticipant(USER, MEETING);

        verify(meetingNode).removeParticipant(ROOM, USER, NOW);
      }

      @Test
      void unreachableNode_doesNotBlockTheRemoval() {
        doThrow(new VideoServerUnreachableException("down"))
            .when(meetingNode)
            .removeParticipant(ROOM, USER, NOW);

        assertDoesNotThrow(() -> service.destroyMeetingParticipant(USER, MEETING));
      }

      @Test
      void rejectedRemoval_isLoggedWithItsCode_andDoesNotBlockTheRemoval() {
        doThrow(
                new VideoServerException(
                    "Videoserver RemoveParticipant failed with status 401 (unauthenticated): bad"))
            .when(meetingNode)
            .removeParticipant(ROOM, USER, NOW);
        ListAppender<ILoggingEvent> logs = captureLogs();
        try {
          assertDoesNotThrow(() -> service.destroyMeetingParticipant(USER, MEETING));
        } finally {
          stopCapturing(logs);
        }

        ILoggingEvent log = logs.list.getLast();
        assertEquals(Level.WARN, log.getLevel());
        assertEquals(
            String.format(
                "Removal of participant %s from videoserver room %s failed, they leave the meeting"
                    + " anyway: Videoserver RemoveParticipant failed with status 401"
                    + " (unauthenticated): bad",
                USER, ROOM),
            log.getFormattedMessage());
      }

      @Test
      void meetingWithoutANode_callsNothing() {
        nodeOfTheMeeting = Optional.empty();

        service.destroyMeetingParticipant(USER, MEETING);

        verifyNoInteractions(meetingNode, newNode);
      }

      @Test
      void meetingWithoutASessionRoom_callsNothing() {
        meetingState(true, null);

        service.destroyMeetingParticipant(USER, MEETING);

        verifyNoInteractions(meetingNode, newNode);
      }
    }

    @Nested
    class KickMeetingParticipant {

      @Test
      void removesAtOnce_revokingTokensUpToTheEndOfTheCurrentSecond() {
        now = NOW.plusMillis(700);

        service.kickMeetingParticipant(USER, MEETING);

        verify(meetingNode).removeParticipant(ROOM, USER, CUTOFF);
        verifyNoMoreInteractions(meetingNode);
      }

      @Test
      void unreachableNode_neverFailsTheKick() {
        doThrow(new VideoServerUnreachableException("down"))
            .when(meetingNode)
            .removeParticipant(ROOM, USER, CUTOFF);

        assertDoesNotThrow(() -> service.kickMeetingParticipant(USER, MEETING));
      }

      @Test
      void rejectedRemoval_neverFailsTheKick_andIsLoggedWithItsCode() {
        doThrow(
                new VideoServerException(
                    "Videoserver RemoveParticipant failed with status 404 (not_found): no room"))
            .when(meetingNode)
            .removeParticipant(ROOM, USER, CUTOFF);
        ListAppender<ILoggingEvent> logs = captureLogs();
        try {
          assertDoesNotThrow(() -> service.kickMeetingParticipant(USER, MEETING));
        } finally {
          stopCapturing(logs);
        }

        ILoggingEvent log = logs.list.getLast();
        assertEquals(Level.WARN, log.getLevel());
        assertTrue(log.getFormattedMessage().contains("(not_found)"));
        assertTrue(log.getFormattedMessage().contains("they are kicked anyway"));
      }

      @Test
      void meetingWithoutANode_callsNothing() {
        nodeOfTheMeeting = Optional.empty();

        service.kickMeetingParticipant(USER, MEETING);

        verifyNoInteractions(meetingNode, newNode);
      }
    }

    @Nested
    class MuteAudioStream {

      private static final byte[] NOTICE =
          ("{\"type\":\"microphoneMuted\",\"moderatorId\":\"" + OTHER_USER + "\"}")
              .getBytes(StandardCharsets.UTF_8);

      @Test
      void mutesEveryUnmutedMicrophoneTrack_only_thenTellsTheParticipantAlone() {
        connected(
            Map.of(),
            new Track("TR_cam", "CAMERA", false),
            new Track("TR_screen", "SCREEN_SHARE", false),
            new Track("TR_mic1", "MICROPHONE", false),
            new Track("TR_mic2", "MICROPHONE", true),
            new Track("TR_mic3", "MICROPHONE", false));

        service.muteAudioStream(USER, MEETING, OTHER_USER);

        InOrder order = inOrder(meetingNode);
        order.verify(meetingNode).mutePublishedTrack(ROOM, USER, "TR_mic1");
        order.verify(meetingNode).mutePublishedTrack(ROOM, USER, "TR_mic3");
        order.verify(meetingNode).sendData(ROOM, List.of(USER), "carbonio.moderation", NOTICE);
        verify(meetingNode, never()).mutePublishedTrack(ROOM, USER, "TR_mic2");
        verify(meetingNode, never()).mutePublishedTrack(ROOM, USER, "TR_cam");
        verify(meetingNode, never()).mutePublishedTrack(ROOM, USER, "TR_screen");
      }

      @Test
      void noPublishedMicrophone_mutesNothing_andSendsNoNotice() {
        connected(Map.of(), new Track("TR_cam", "CAMERA", false));

        service.muteAudioStream(USER, MEETING, OTHER_USER);

        verify(meetingNode, never()).mutePublishedTrack(anyString(), anyString(), anyString());
        verify(meetingNode, never()).sendData(any(), any(), any(), any());
      }

      @Test
      void microphoneAlreadyMuted_sendsNoNotice() {
        connected(Map.of(), new Track("TR_mic", "MICROPHONE", true));

        service.muteAudioStream(USER, MEETING, OTHER_USER);

        verify(meetingNode, never()).mutePublishedTrack(anyString(), anyString(), anyString());
        verify(meetingNode, never()).sendData(any(), any(), any(), any());
      }

      @Test
      void participantNotConnectedToMedia_hasNothingToMute() {
        when(meetingNode.getParticipant(ROOM, USER)).thenReturn(Optional.empty());

        service.muteAudioStream(USER, MEETING, OTHER_USER);

        verify(meetingNode, never()).mutePublishedTrack(anyString(), anyString(), anyString());
        verify(meetingNode, never()).sendData(any(), any(), any(), any());
      }

      @Test
      void failingMute_failsTheModeration_andSendsNoNotice() {
        connected(Map.of(), new Track("TR_mic", "MICROPHONE", false));
        doThrow(new VideoServerException("rejected"))
            .when(meetingNode)
            .mutePublishedTrack(ROOM, USER, "TR_mic");

        assertThrows(
            VideoServerException.class, () -> service.muteAudioStream(USER, MEETING, OTHER_USER));
        verify(meetingNode, never()).sendData(any(), any(), any(), any());
      }

      @Test
      void failingNotice_isLogged_andTheMuteStands() {
        connected(Map.of(), new Track("TR_mic", "MICROPHONE", false));
        doThrow(new VideoServerException("SendData failed with status 500"))
            .when(meetingNode)
            .sendData(ROOM, List.of(USER), "carbonio.moderation", NOTICE);

        assertDoesNotThrow(() -> service.muteAudioStream(USER, MEETING, OTHER_USER));
        verify(meetingNode).mutePublishedTrack(ROOM, USER, "TR_mic");
      }

      @Test
      void unreachableNode_failsTheModeration() {
        when(meetingNode.getParticipant(ROOM, USER))
            .thenThrow(new VideoServerUnreachableException("down"));

        assertThrows(
            VideoServerException.class, () -> service.muteAudioStream(USER, MEETING, OTHER_USER));
      }
    }

    @Nested
    class SetHandRaised {

      @Test
      void raisesTheHand_withTheWscTimeInMilliseconds_throughTheAttributesOnly() {
        now = NOW.plusMillis(42);
        connected(Map.of());

        service.setHandRaised(USER, MEETING, true, null);

        verify(meetingNode)
            .updateParticipantAttributes(
                ROOM, USER, Map.of("hand_raised_at", "2026-12-11T10:00:00.042Z"));
      }

      @Test
      void wholeSecond_stillCarriesItsMilliseconds() {
        connected(Map.of());

        service.setHandRaised(USER, MEETING, true, null);

        verify(meetingNode)
            .updateParticipantAttributes(
                ROOM, USER, Map.of("hand_raised_at", "2026-12-11T10:00:00.000Z"));
      }

      @Test
      void lowersTheHand_byDeletingTheAttribute() {
        connected(Map.of("hand_raised_at", "2026-12-11T09:59:00.000Z"));

        service.setHandRaised(USER, MEETING, false, null);

        verify(meetingNode)
            .updateParticipantAttributes(ROOM, USER, Map.of("hand_raised_at", ""));
      }

      @Test
      void loweredOnItsOwn_sendsNoNotice() {
        connected(Map.of("hand_raised_at", "2026-12-11T09:59:00.000Z"));

        service.setHandRaised(USER, MEETING, false, null);

        verify(meetingNode)
            .updateParticipantAttributes(ROOM, USER, Map.of("hand_raised_at", ""));
        verify(meetingNode, never()).sendData(any(), any(), any(), any());
      }

      @Test
      void loweredByAModerator_thenTellsTheParticipantAloneWho() {
        connected(Map.of("hand_raised_at", "2026-12-11T09:59:00.000Z"));

        service.setHandRaised(USER, MEETING, false, OTHER_USER);

        InOrder order = inOrder(meetingNode);
        order
            .verify(meetingNode)
            .updateParticipantAttributes(ROOM, USER, Map.of("hand_raised_at", ""));
        order
            .verify(meetingNode)
            .sendData(
                ROOM,
                List.of(USER),
                "carbonio.moderation",
                ("{\"type\":\"handLowered\",\"moderatorId\":\"" + OTHER_USER + "\"}")
                    .getBytes(StandardCharsets.UTF_8));
      }

      @Test
      void handAlreadyDown_whenAModeratorLowersIt_sendsNoNotice() {
        connected(Map.of());

        service.setHandRaised(USER, MEETING, false, OTHER_USER);

        verify(meetingNode, never()).updateParticipantAttributes(any(), any(), any());
        verify(meetingNode, never()).sendData(any(), any(), any(), any());
      }

      @Test
      void failingUpdate_byAModerator_sendsNoNotice() {
        connected(Map.of("hand_raised_at", "2026-12-11T09:59:00.000Z"));
        doThrow(new VideoServerException("UpdateParticipant failed with status 500"))
            .when(meetingNode)
            .updateParticipantAttributes(ROOM, USER, Map.of("hand_raised_at", ""));

        assertThrows(
            VideoServerException.class,
            () -> service.setHandRaised(USER, MEETING, false, OTHER_USER));
        verify(meetingNode, never()).sendData(any(), any(), any(), any());
      }

      @Test
      void failingNotice_isLogged_andTheHandStaysDown() {
        connected(Map.of("hand_raised_at", "2026-12-11T09:59:00.000Z"));
        doThrow(new VideoServerException("SendData failed with status 500"))
            .when(meetingNode)
            .sendData(any(), any(), any(), any());

        assertDoesNotThrow(() -> service.setHandRaised(USER, MEETING, false, OTHER_USER));
        verify(meetingNode)
            .updateParticipantAttributes(ROOM, USER, Map.of("hand_raised_at", ""));
      }

      @Test
      void handAlreadyRaised_keepsItsTime() {
        connected(Map.of("hand_raised_at", "2026-12-11T09:59:00.000Z"));

        service.setHandRaised(USER, MEETING, true, null);

        verify(meetingNode, never()).updateParticipantAttributes(any(), any(), any());
      }

      @Test
      void handAlreadyDown_changesNothing() {
        connected(Map.of("other", "kept"));

        service.setHandRaised(USER, MEETING, false, null);

        verify(meetingNode, never()).updateParticipantAttributes(any(), any(), any());
      }

      @Test
      void participantNotConnected_isAVideoServerFailure() {
        when(meetingNode.getParticipant(ROOM, USER)).thenReturn(Optional.empty());

        VideoServerException error =
            assertThrows(
                VideoServerException.class, () -> service.setHandRaised(USER, MEETING, true, null));

        assertEquals(
            USER + " is not connected to videoserver room " + ROOM, error.getDebugInfo());
        verify(meetingNode, never()).updateParticipantAttributes(any(), any(), any());
      }

      @Test
      void meetingWithoutANode_isAVideoServerFailure() {
        nodeOfTheMeeting = Optional.empty();

        assertThrows(
            VideoServerException.class, () -> service.setHandRaised(USER, MEETING, true, null));
        verifyNoInteractions(meetingNode, newNode);
      }

      @Test
      void meetingWithoutASessionRoom_isAVideoServerFailure() {
        meetingState(true, null);

        assertThrows(
            VideoServerException.class, () -> service.setHandRaised(USER, MEETING, true, null));
        verifyNoInteractions(meetingNode, newNode);
      }
    }

    @Nested
    class Presence {

      @Test
      void connectedIdentities_areThoseListedInTheSessionRoom_exceptDisconnectedOnes() {
        when(meetingNode.listParticipants(ROOM))
            .thenReturn(
                List.of(
                    participant(USER, "PA_1", "ACTIVE"),
                    participant(OTHER_USER, "PA_2", "JOINING"),
                    participant("carbonio-recorder", "PA_3", "DISCONNECTED")));

        assertEquals(
            Optional.of(Set.of(USER, OTHER_USER)), service.getConnectedIdentities(MEETING));
      }

      @Test
      void meetingWithoutASessionRoomOrANode_hasNobodyConnected() {
        meetingState(true, null);
        assertEquals(Optional.of(Set.of()), service.getConnectedIdentities(MEETING));

        meetingState(true, ROOM);
        nodeOfTheMeeting = Optional.empty();
        assertEquals(Optional.of(Set.of()), service.getConnectedIdentities(MEETING));
        verifyNoInteractions(meetingNode, newNode);
      }

      @Test
      void unreachableNode_cannotTellWhoIsConnected() {
        when(meetingNode.listParticipants(ROOM))
            .thenThrow(new VideoServerUnreachableException("down"));

        assertEquals(Optional.empty(), service.getConnectedIdentities(MEETING));
      }

      @Test
      void anotherConnectionOfTheIdentity_isConnectedAgain() {
        when(meetingNode.getParticipant(ROOM, USER))
            .thenReturn(Optional.of(participant(USER, "PA_new", "JOINED")));

        assertTrue(service.isConnectedAgain(MEETING, USER, "PA_left"));
      }

      @Test
      void theConnectionThatLeft_orNone_orADisconnectedOne_isNotConnectedAgain() {
        when(meetingNode.getParticipant(ROOM, USER))
            .thenReturn(Optional.of(participant(USER, "PA_left", "ACTIVE")))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(participant(USER, "PA_new", "DISCONNECTED")));

        assertFalse(service.isConnectedAgain(MEETING, USER, "PA_left"));
        assertFalse(service.isConnectedAgain(MEETING, USER, "PA_left"));
        assertFalse(service.isConnectedAgain(MEETING, USER, "PA_left"));
      }

      @Test
      void unreachableNode_cannotTellWhetherTheIdentityIsBack() {
        when(meetingNode.getParticipant(ROOM, USER))
            .thenThrow(new VideoServerUnreachableException("down"));

        assertThrows(
            VideoServerException.class, () -> service.isConnectedAgain(MEETING, USER, "PA_left"));
      }

      private VideoServerParticipant participant(String identity, String sid, String state) {
        return new VideoServerParticipant(identity, sid, state, List.of(), Map.of());
      }
    }

    private void connected(Map<String, String> attributes, Track... tracks) {
      when(meetingNode.getParticipant(ROOM, USER))
          .thenReturn(
              Optional.of(
                  new VideoServerParticipant(USER, "PA_1", "ACTIVE", List.of(tracks), attributes)));
    }
  }

  @Nested
  class Health {

    @Test
    void probeAnswered_isAHeartbeatOfTheVideoServer() {
      when(injectedClient.isHealthy()).thenReturn(true);

      service.probe();

      verify(monitor).onHeartbeat("carbonio-videoserver");
    }

    @Test
    void probeNotAnswered_isNoHeartbeat() {
      when(injectedClient.isHealthy()).thenReturn(false);

      service.probe();

      verify(monitor, never()).onHeartbeat(any());
    }

    @Test
    void isAlive_followsTheVideoServerHealth() {
      when(injectedClient.isHealthy()).thenReturn(true).thenReturn(false);

      assertTrue(service.isAlive());
      assertFalse(service.isAlive());
    }
  }
}
