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
import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.exception.VideoServerUnreachableException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.DeferredVideoServerCalls;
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
import com.zextras.carbonio.chats.core.repository.ParticipantRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;

@UnitTest
class VideoServerServiceImplTest {

  private static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");
  private static final OffsetDateTime STOPPED_SESSION =
      OffsetDateTime.parse("2026-12-11T09:00:00Z");
  private static final OffsetDateTime NEW_SESSION = OffsetDateTime.parse("2026-12-11T10:00:01Z");
  private static final String MEETING = "3a7f5a0e-1a2b-4c3d-8e9f-001122334455";
  private static final String USER = "9b2e1f30-0000-4000-8000-000000000001";
  private static final String OTHER_USER = "9b2e1f30-0000-4000-8000-000000000002";
  private static final Instant CUTOFF = NOW.plusSeconds(1);

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final VideoServerClient meetingNode = mock(VideoServerClient.class, "meetingNode");
  private final VideoServerClient newNode = mock(VideoServerClient.class, "newNode");
  private final VideoServerClient injectedClient = mock(VideoServerClient.class, "injected");
  private final VideoServerMonitor monitor = mock(VideoServerMonitor.class);
  private final MeetingRepository meetingRepository = mock(MeetingRepository.class);
  private final ParticipantRepository participantRepository = mock(ParticipantRepository.class);
  private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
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
    service =
        new VideoServerServiceImpl(
            injectedClient,
            monitor,
            new LiveKitAccessTokens(config, objectMapper, clock),
            meetingRepository,
            participantRepository,
            new DeferredVideoServerCalls(scheduler, DeferredVideoServerCalls.GRACE) {},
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

  private Runnable deferredCall() {
    ArgumentCaptor<Runnable> call = ArgumentCaptor.forClass(Runnable.class);
    verify(scheduler).schedule(call.capture(), eq(1500L), eq(TimeUnit.MILLISECONDS));
    return call.getValue();
  }

  private void meetingState(boolean active, OffsetDateTime startedAt) {
    when(meetingRepository.getById(MEETING))
        .thenReturn(Optional.of(Meeting.create().id(MEETING).active(active).startedAt(startedAt)));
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
      void createsTheRoomOnTheMeetingNode() {
        service.startMeeting(MEETING);

        verify(meetingNode).createRoom(MEETING);
        assertEquals(List.of("afterMeetingStarted:meetingNode"), hooks);
      }

      @Test
      void meetingWithoutANode_isOpenedOnANewNode() {
        nodeOfTheMeeting = Optional.empty();

        service.startMeeting(MEETING);

        verify(newNode).createRoom(MEETING);
        assertEquals(List.of("clientForNewMeeting", "afterMeetingStarted:newNode"), hooks);
      }

      @Test
      void failingRoomCreation_failsTheStart() {
        doThrow(new VideoServerUnreachableException("down")).when(meetingNode).createRoom(MEETING);

        assertThrows(VideoServerException.class, () -> service.startMeeting(MEETING));
        assertTrue(hooks.isEmpty());
      }
    }

    @Nested
    class StopMeeting {

      @Test
      void forgetsTheNodeAtOnce_butDeletesTheRoomOnlyAfterTheGrace() {
        meetingState(true, STOPPED_SESSION);

        service.stopMeeting(MEETING, List.of(USER));

        assertEquals(List.of("afterMeetingStopped"), hooks);
        verify(meetingNode, never()).deleteRoom(any());
        meetingState(false, null);
        when(meetingNode.deleteRoom(MEETING)).thenReturn(true);
        deferredCall().run();
        verify(meetingNode).deleteRoom(MEETING);
      }

      @Test
      void calledAfterTheMeetingWasDeactivated_deletesTheRoom() {
        meetingState(false, null);

        service.stopMeeting(MEETING, List.of(USER));
        deferredCall().run();

        verify(meetingNode).deleteRoom(MEETING);
      }

      @Test
      void meetingDeletedMeanwhile_deletesTheRoom() {
        meetingState(true, STOPPED_SESSION);
        service.stopMeeting(MEETING, List.of(USER));
        when(meetingRepository.getById(MEETING)).thenReturn(Optional.empty());

        deferredCall().run();

        verify(meetingNode).deleteRoom(MEETING);
      }

      @Test
      void sameSessionStillActive_isNotARestart_soTheRoomIsDeleted() {
        meetingState(true, STOPPED_SESSION);

        service.stopMeeting(MEETING, List.of(USER));
        deferredCall().run();

        verify(meetingNode).deleteRoom(MEETING);
      }

      @Test
      void meetingRestartedWithinTheGrace_onTheSameNode_keepsItsNewRoom() {
        meetingState(false, null);
        service.stopMeeting(MEETING, List.of(USER));
        meetingState(true, NEW_SESSION);

        deferredCall().run();

        verify(meetingNode, never()).deleteRoom(any());
      }

      @Test
      void meetingRestartedWithinTheGrace_afterAStopThatSawTheOldSession_keepsItsNewRoom() {
        meetingState(true, STOPPED_SESSION);
        service.stopMeeting(MEETING, List.of(USER));
        meetingState(true, NEW_SESSION);

        deferredCall().run();

        verify(meetingNode, never()).deleteRoom(any());
      }

      @Test
      void meetingRestartedWithinTheGrace_onAnotherNode_stillDeletesTheOldRoom() {
        meetingState(false, null);
        service.stopMeeting(MEETING, List.of(USER));
        meetingState(true, NEW_SESSION);
        nodeOfTheMeeting = Optional.of(newNode);

        deferredCall().run();

        verify(meetingNode).deleteRoom(MEETING);
        verifyNoInteractions(newNode);
      }

      @Test
      void roomAlreadyGone_isNotAnError() {
        meetingState(false, null);
        when(meetingNode.deleteRoom(MEETING)).thenReturn(false);

        service.stopMeeting(MEETING, List.of(USER));

        assertDoesNotThrow(() -> deferredCall().run());
      }

      @Test
      void unreachableNode_neverFailsTheStop() {
        meetingState(false, null);
        when(meetingNode.deleteRoom(MEETING))
            .thenThrow(new VideoServerUnreachableException("down"));

        assertDoesNotThrow(() -> service.stopMeeting(MEETING, List.of(USER)));
        assertDoesNotThrow(() -> deferredCall().run());
        assertEquals(List.of("afterMeetingStopped"), hooks);
      }

      @Test
      void rejectedDeletion_neverFailsTheStop() {
        meetingState(false, null);
        when(meetingNode.deleteRoom(MEETING)).thenThrow(new VideoServerException("rejected"));

        assertDoesNotThrow(() -> service.stopMeeting(MEETING, List.of(USER)));
        assertDoesNotThrow(() -> deferredCall().run());
        assertEquals(List.of("afterMeetingStopped"), hooks);
      }

      @Test
      void afterDeletingTheRoom_revokesTheTokensOfEveryParticipant_upToTheSecondOfTheCall() {
        meetingState(true, STOPPED_SESSION);
        service.stopMeeting(MEETING, List.of(USER, OTHER_USER));
        verify(meetingNode, never()).removeParticipant(any(), any(), any());
        meetingState(false, null);
        when(meetingNode.deleteRoom(MEETING)).thenReturn(true);
        now = NOW.plusMillis(1700);

        deferredCall().run();

        InOrder closing = inOrder(meetingNode);
        closing.verify(meetingNode).deleteRoom(MEETING);
        closing.verify(meetingNode).removeParticipant(MEETING, USER, NOW.plusSeconds(2));
        closing.verify(meetingNode).removeParticipant(MEETING, OTHER_USER, NOW.plusSeconds(2));
        verifyNoMoreInteractions(meetingNode);
      }

      @Test
      void meetingRestartedWithinTheGrace_removesOnlyWhoDidNotJoinItAgain() {
        meetingState(true, STOPPED_SESSION);
        service.stopMeeting(MEETING, List.of(USER, OTHER_USER));
        meetingState(true, NEW_SESSION);
        when(participantRepository.getById(MEETING, USER))
            .thenReturn(Optional.of(Participant.create(Meeting.create().id(MEETING), USER)));

        deferredCall().run();

        verify(meetingNode, never()).deleteRoom(any());
        verify(meetingNode).removeParticipant(MEETING, OTHER_USER, CUTOFF);
        verify(meetingNode, never()).removeParticipant(eq(MEETING), eq(USER), any());
      }

      @Test
      void failedDeletion_stillRevokesTheTokens() {
        meetingState(false, null);
        when(meetingNode.deleteRoom(MEETING)).thenThrow(new VideoServerException("rejected"));
        service.stopMeeting(MEETING, List.of(USER));

        assertDoesNotThrow(() -> deferredCall().run());

        verify(meetingNode).removeParticipant(MEETING, USER, CUTOFF);
      }

      @Test
      void rejectedRevocation_doesNotStopTheOthers() {
        meetingState(false, null);
        doThrow(new VideoServerException("rejected"))
            .when(meetingNode)
            .removeParticipant(MEETING, USER, CUTOFF);
        service.stopMeeting(MEETING, List.of(USER, OTHER_USER));

        assertDoesNotThrow(() -> deferredCall().run());

        verify(meetingNode).removeParticipant(MEETING, OTHER_USER, CUTOFF);
      }

      @Test
      void unreachableNode_isNotAskedForTheOtherRevocations() {
        meetingState(false, null);
        doThrow(new VideoServerUnreachableException("down"))
            .when(meetingNode)
            .removeParticipant(MEETING, USER, CUTOFF);
        service.stopMeeting(MEETING, List.of(USER, OTHER_USER));

        assertDoesNotThrow(() -> deferredCall().run());

        verify(meetingNode, never()).removeParticipant(MEETING, OTHER_USER, CUTOFF);
      }

      @Test
      void meetingWithoutANode_onlyForgetsIt() {
        nodeOfTheMeeting = Optional.empty();

        service.stopMeeting(MEETING, List.of(USER));

        verifyNoInteractions(meetingNode, newNode, scheduler);
        assertEquals(List.of("afterMeetingStopped"), hooks);
      }
    }

    @Nested
    class GetConnection {

      @Test
      void opensTheRoom_andReturnsThePathAndAParticipantToken() throws Exception {
        VideoServerConnection connection = service.getConnection(USER, MEETING);

        verify(meetingNode).createRoom(MEETING);
        assertEquals("/services/videoserver", connection.path());
        JsonNode claims =
            objectMapper.readTree(
                Base64.getUrlDecoder().decode(connection.token().split("\\.")[1]));
        assertEquals(USER, claims.get("sub").asText());
        assertEquals(MEETING, claims.get("video").get("room").asText());
        assertTrue(claims.get("video").get("roomJoin").asBoolean());
        assertTrue(hooks.isEmpty());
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
        doThrow(new VideoServerException("rejected")).when(meetingNode).createRoom(MEETING);

        assertThrows(VideoServerException.class, () -> service.getConnection(USER, MEETING));
      }
    }

    @Nested
    class DestroyMeetingParticipant {

      @Test
      void removesTheParticipant_revokingTokensIssuedBeforeNow() {
        service.destroyMeetingParticipant(USER, MEETING);

        verify(meetingNode).removeParticipant(MEETING, USER, NOW);
      }

      @Test
      void unreachableNode_doesNotBlockTheRemoval() {
        doThrow(new VideoServerUnreachableException("down"))
            .when(meetingNode)
            .removeParticipant(MEETING, USER, NOW);

        assertDoesNotThrow(() -> service.destroyMeetingParticipant(USER, MEETING));
      }

      @Test
      void rejectedRemoval_isLoggedWithItsCode_andDoesNotBlockTheRemoval() {
        doThrow(
                new VideoServerException(
                    "Videoserver RemoveParticipant failed with status 401 (unauthenticated): bad"))
            .when(meetingNode)
            .removeParticipant(MEETING, USER, NOW);
        Logger logger = (Logger) LoggerFactory.getLogger(ChatsLogger.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
          assertDoesNotThrow(() -> service.destroyMeetingParticipant(USER, MEETING));
        } finally {
          logger.detachAppender(logs);
        }

        ILoggingEvent log = logs.list.getLast();
        assertEquals(Level.WARN, log.getLevel());
        assertEquals(
            String.format(
                "Removal of participant %s from videoserver room %s failed, they leave the meeting"
                    + " anyway: Videoserver RemoveParticipant failed with status 401"
                    + " (unauthenticated): bad",
                USER, MEETING),
            log.getFormattedMessage());
      }

      @Test
      void meetingWithoutANode_callsNothing() {
        nodeOfTheMeeting = Optional.empty();

        service.destroyMeetingParticipant(USER, MEETING);

        verifyNoInteractions(meetingNode, newNode);
      }
    }

    @Nested
    class KickMeetingParticipant {

      @Test
      void callsNothingAtOnce_thenRemovesAfterTheGrace_revokingTokensUpToTheSecondOfTheRemoval() {
        service.kickMeetingParticipant(USER, MEETING);

        verifyNoInteractions(meetingNode);
        now = NOW.plusMillis(1700);
        when(participantRepository.getById(MEETING, USER)).thenReturn(Optional.empty());
        deferredCall().run();
        verify(meetingNode).removeParticipant(MEETING, USER, NOW.plusSeconds(2));
        verifyNoMoreInteractions(meetingNode);
      }

      @Test
      void userWhoJoinedAgainWithinTheGrace_keepsTheNewConnectionAndToken() {
        service.kickMeetingParticipant(USER, MEETING);
        when(participantRepository.getById(MEETING, USER))
            .thenReturn(Optional.of(Participant.create(Meeting.create().id(MEETING), USER)));

        deferredCall().run();

        verifyNoInteractions(meetingNode);
      }

      @Test
      void unreachableNode_neverFailsTheKick() {
        when(participantRepository.getById(MEETING, USER)).thenReturn(Optional.empty());
        doThrow(new VideoServerUnreachableException("down"))
            .when(meetingNode)
            .removeParticipant(MEETING, USER, CUTOFF);

        assertDoesNotThrow(() -> service.kickMeetingParticipant(USER, MEETING));
        assertDoesNotThrow(() -> deferredCall().run());
      }

      @Test
      void rejectedRemoval_neverFailsTheKick() {
        when(participantRepository.getById(MEETING, USER)).thenReturn(Optional.empty());
        doThrow(new VideoServerException("rejected"))
            .when(meetingNode)
            .removeParticipant(MEETING, USER, CUTOFF);

        assertDoesNotThrow(() -> service.kickMeetingParticipant(USER, MEETING));
        assertDoesNotThrow(() -> deferredCall().run());
        verify(meetingNode).removeParticipant(MEETING, USER, CUTOFF);
      }

      @Test
      void meetingWithoutANode_schedulesNothing() {
        nodeOfTheMeeting = Optional.empty();

        service.kickMeetingParticipant(USER, MEETING);

        verifyNoInteractions(meetingNode, newNode, scheduler);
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
        order.verify(meetingNode).mutePublishedTrack(MEETING, USER, "TR_mic1");
        order.verify(meetingNode).mutePublishedTrack(MEETING, USER, "TR_mic3");
        order.verify(meetingNode).sendData(MEETING, List.of(USER), "carbonio.moderation", NOTICE);
        verify(meetingNode, never()).mutePublishedTrack(MEETING, USER, "TR_mic2");
        verify(meetingNode, never()).mutePublishedTrack(MEETING, USER, "TR_cam");
        verify(meetingNode, never()).mutePublishedTrack(MEETING, USER, "TR_screen");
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
        when(meetingNode.getParticipant(MEETING, USER)).thenReturn(Optional.empty());

        service.muteAudioStream(USER, MEETING, OTHER_USER);

        verify(meetingNode, never()).mutePublishedTrack(anyString(), anyString(), anyString());
        verify(meetingNode, never()).sendData(any(), any(), any(), any());
      }

      @Test
      void failingMute_failsTheModeration_andSendsNoNotice() {
        connected(Map.of(), new Track("TR_mic", "MICROPHONE", false));
        doThrow(new VideoServerException("rejected"))
            .when(meetingNode)
            .mutePublishedTrack(MEETING, USER, "TR_mic");

        assertThrows(
            VideoServerException.class, () -> service.muteAudioStream(USER, MEETING, OTHER_USER));
        verify(meetingNode, never()).sendData(any(), any(), any(), any());
      }

      @Test
      void failingNotice_isLogged_andTheMuteStands() {
        connected(Map.of(), new Track("TR_mic", "MICROPHONE", false));
        doThrow(new VideoServerException("SendData failed with status 500"))
            .when(meetingNode)
            .sendData(MEETING, List.of(USER), "carbonio.moderation", NOTICE);

        assertDoesNotThrow(() -> service.muteAudioStream(USER, MEETING, OTHER_USER));
        verify(meetingNode).mutePublishedTrack(MEETING, USER, "TR_mic");
      }

      @Test
      void unreachableNode_failsTheModeration() {
        when(meetingNode.getParticipant(MEETING, USER))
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
                MEETING, USER, Map.of("hand_raised_at", "2026-12-11T10:00:00.042Z"));
      }

      @Test
      void wholeSecond_stillCarriesItsMilliseconds() {
        connected(Map.of());

        service.setHandRaised(USER, MEETING, true, null);

        verify(meetingNode)
            .updateParticipantAttributes(
                MEETING, USER, Map.of("hand_raised_at", "2026-12-11T10:00:00.000Z"));
      }

      @Test
      void lowersTheHand_byDeletingTheAttribute() {
        connected(Map.of("hand_raised_at", "2026-12-11T09:59:00.000Z"));

        service.setHandRaised(USER, MEETING, false, null);

        verify(meetingNode)
            .updateParticipantAttributes(MEETING, USER, Map.of("hand_raised_at", ""));
      }

      @Test
      void loweredOnItsOwn_sendsNoNotice() {
        connected(Map.of("hand_raised_at", "2026-12-11T09:59:00.000Z"));

        service.setHandRaised(USER, MEETING, false, null);

        verify(meetingNode)
            .updateParticipantAttributes(MEETING, USER, Map.of("hand_raised_at", ""));
        verify(meetingNode, never()).sendData(any(), any(), any(), any());
      }

      @Test
      void loweredByAModerator_thenTellsTheParticipantAloneWho() {
        connected(Map.of("hand_raised_at", "2026-12-11T09:59:00.000Z"));

        service.setHandRaised(USER, MEETING, false, OTHER_USER);

        InOrder order = inOrder(meetingNode);
        order
            .verify(meetingNode)
            .updateParticipantAttributes(MEETING, USER, Map.of("hand_raised_at", ""));
        order
            .verify(meetingNode)
            .sendData(
                MEETING,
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
            .updateParticipantAttributes(MEETING, USER, Map.of("hand_raised_at", ""));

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
            .updateParticipantAttributes(MEETING, USER, Map.of("hand_raised_at", ""));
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
        when(meetingNode.getParticipant(MEETING, USER)).thenReturn(Optional.empty());

        VideoServerException error =
            assertThrows(
                VideoServerException.class, () -> service.setHandRaised(USER, MEETING, true, null));

        assertEquals(
            USER + " is not connected to videoserver room " + MEETING, error.getDebugInfo());
        verify(meetingNode, never()).updateParticipantAttributes(any(), any(), any());
      }

      @Test
      void meetingWithoutANode_isAVideoServerFailure() {
        nodeOfTheMeeting = Optional.empty();

        assertThrows(
            VideoServerException.class, () -> service.setHandRaised(USER, MEETING, true, null));
        verifyNoInteractions(meetingNode, newNode);
      }
    }

    private void connected(Map<String, String> attributes, Track... tracks) {
      when(meetingNode.getParticipant(MEETING, USER))
          .thenReturn(Optional.of(new VideoServerParticipant(USER, List.of(tracks), attributes)));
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
