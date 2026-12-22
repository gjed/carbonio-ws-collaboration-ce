// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.async.model.DomainEvent;
import com.zextras.carbonio.async.model.MediaType;
import com.zextras.carbonio.async.model.MeetingAudioStreamChanged;
import com.zextras.carbonio.async.model.MeetingMediaStreamChanged;
import com.zextras.carbonio.async.model.MeetingParticipantClashed;
import com.zextras.carbonio.async.model.MeetingParticipantHandRaised;
import com.zextras.carbonio.async.model.MeetingParticipantHandRaisedList;
import com.zextras.carbonio.async.model.MeetingParticipantJoined;
import com.zextras.carbonio.async.model.MeetingParticipantLeft;
import com.zextras.carbonio.async.model.MeetingParticipantLeftReason;
import com.zextras.carbonio.async.model.MeetingParticipantUplinkStatusChanged;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.data.entity.*;
import com.zextras.carbonio.chats.core.data.model.StaleParticipant;
import com.zextras.carbonio.chats.core.data.type.JoinStatus;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.data.type.RoomType;
import com.zextras.carbonio.chats.core.data.type.UserType;
import com.zextras.carbonio.chats.core.exception.BadRequestException;
import com.zextras.carbonio.chats.core.exception.ChatsHttpException;
import com.zextras.carbonio.chats.core.exception.ConflictException;
import com.zextras.carbonio.chats.core.exception.ForbiddenException;
import com.zextras.carbonio.chats.core.exception.NotFoundException;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.infrastructure.event.EventDispatcher;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerService;
import com.zextras.carbonio.chats.core.infrastructure.websocket.EventWebSocketSessions;
import com.zextras.carbonio.chats.core.metrics.ChatsMetrics;
import com.zextras.carbonio.chats.core.repository.ParticipantRepository;
import com.zextras.carbonio.chats.core.repository.RoomRepository;
import com.zextras.carbonio.chats.core.service.*;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.AudioStreamSettingsDto;
import com.zextras.carbonio.chats.model.HandStatusDto;
import com.zextras.carbonio.chats.model.JoinSettingsDto;
import com.zextras.carbonio.chats.model.MediaQualityRequestDto;
import com.zextras.carbonio.chats.model.MediaStreamSettingsDto;
import com.zextras.carbonio.chats.model.MediaStreamSettingsDto.TypeEnum;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.ws.rs.core.Response.Status;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;

@UnitTest
class ParticipantServiceImplTest {

  private static final OffsetDateTime JOINED_AT = OffsetDateTime.parse("2022-01-01T14:30:00Z");

  private final ParticipantService participantService;
  private final MeetingService meetingService;
  private final RoomAccess roomAccess;
  private final RoomRepository roomRepository;
  private final MembersService membersService;
  private final ParticipantRepository participantRepository;
  private final VideoServerService videoServerService;
  private final EventDispatcher eventDispatcher;
  private final Clock clock;
  private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
  private final ChatsMetrics chatsMetrics =
      new ChatsMetrics(meterRegistry, mock(EventWebSocketSessions.class));

  public ParticipantServiceImplTest() {
    this.meetingService = mock(MeetingService.class);
    this.roomAccess = mock(RoomAccess.class);
    this.roomRepository = mock(RoomRepository.class);
    this.membersService = mock(MembersService.class);
    this.participantRepository = mock(ParticipantRepository.class);
    this.videoServerService = mock(VideoServerService.class);
    this.eventDispatcher = mock(EventDispatcher.class);
    this.clock = mock(Clock.class);
    this.participantService =
        new ParticipantServiceImpl(
            meetingService,
            roomAccess,
            roomRepository,
            membersService,
            participantRepository,
            videoServerService,
            eventDispatcher,
            chatsMetrics);
  }

  private double participantsJoined(String userType) {
    return meterRegistry
        .get("carbonio.wsc.meetings.participants.joined")
        .tag("user_type", userType)
        .counter()
        .count();
  }

  private UUID user1Id;
  private UUID user1Queue1;
  private Participant participant1Session1;
  private UUID user2Id;
  private UUID user2Queue1;
  private Participant participant2Session1;
  private UUID user4Id;
  private UUID user4Queue1;
  private Participant participant4Session1;
  private UUID user3Id;
  private UUID user3Queue1;
  private UUID user5Id;
  private UUID user5Queue1;

  private UUID roomId;
  private Room room;

  private UUID scheduledRoomId;
  private Room scheduledRoom;

  private UUID permanentMeetingId;
  private Meeting permanentMeeting;
  private UUID meeting2Id;
  private Meeting meeting2;

  private UUID scheduledMeetingId;
  private Meeting scheduledMeeting;

  @BeforeEach
  void init() {
    when(clock.instant()).thenReturn(Instant.parse("2022-01-01T11:00:00Z"));
    when(clock.getZone()).thenReturn(ZoneId.systemDefault());

    user1Id = UUID.randomUUID();
    user1Queue1 = UUID.randomUUID();
    participant1Session1 =
        ParticipantBuilder.create(Meeting.create(), user1Id.toString())
            .queueId(user1Queue1)
            .audioStreamOn(false)
            .videoStreamOn(false)
            .screenStreamOn(false)
            .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
            .build();
    user2Id = UUID.randomUUID();
    user2Queue1 = UUID.randomUUID();
    participant2Session1 =
        ParticipantBuilder.create(Meeting.create(), user2Id.toString())
            .queueId(user2Queue1)
            .audioStreamOn(false)
            .videoStreamOn(false)
            .screenStreamOn(false)
            .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
            .build();
    user4Id = UUID.randomUUID();
    user4Queue1 = UUID.randomUUID();
    participant4Session1 =
        ParticipantBuilder.create(Meeting.create(), user4Id.toString())
            .queueId(user4Queue1)
            .audioStreamOn(true)
            .videoStreamOn(true)
            .screenStreamOn(true)
            .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
            .build();
    user3Id = UUID.randomUUID();
    user3Queue1 = UUID.randomUUID();
    user5Id = UUID.randomUUID();
    user5Queue1 = UUID.randomUUID();

    roomId = UUID.randomUUID();
    room = Room.create();
    room.id(roomId.toString())
        .type(RoomType.GROUP)
        .name("room1")
        .description("Room one")
        .subscriptions(
            List.of(
                Subscription.create(room, user1Id.toString()).owner(true),
                Subscription.create(room, user2Id.toString()),
                Subscription.create(room, user3Id.toString())));

    scheduledRoomId = UUID.randomUUID();
    scheduledRoom = Room.create();
    scheduledRoom
        .id(scheduledRoomId.toString())
        .type(RoomType.TEMPORARY)
        .name("room1")
        .description("Room one")
        .subscriptions(List.of(Subscription.create(scheduledRoom, user1Id.toString()).owner(true)));

    permanentMeetingId = UUID.randomUUID();
    permanentMeeting =
        MeetingBuilder.create(permanentMeetingId)
            .roomId(roomId)
            .createdAt(OffsetDateTime.parse("2022-01-01T12:00:00Z"))
            .meetingType(MeetingType.PERMANENT)
            .participants(List.of(participant1Session1, participant2Session1, participant4Session1))
            .build();
    meeting2Id = UUID.randomUUID();
    meeting2 =
        MeetingBuilder.create(meeting2Id)
            .roomId(roomId)
            .createdAt(OffsetDateTime.parse("2022-01-01T12:00:00Z"))
            .participants(List.of(participant2Session1))
            .build();

    scheduledMeetingId = UUID.randomUUID();
    scheduledMeeting =
        MeetingBuilder.create(scheduledMeetingId)
            .roomId(scheduledRoomId)
            .createdAt(OffsetDateTime.parse("2022-01-01T12:00:00Z"))
            .meetingType(MeetingType.SCHEDULED)
            .participants(List.of())
            .build();
  }

  @Nested
  @DisplayName("Insert PERMANENT meeting participant tests")
  class InsertPermanentMeetingParticipantTests {

    @Test
    @DisplayName("It inserts the current user as meeting participant")
    void insertMeetingParticipant_testOk() {
      UserPrincipal currentUser = UserPrincipal.create(user3Id).queueId(user3Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.of(room));
      when(participantRepository.insert(any(Participant.class)))
          .thenReturn(
              ParticipantBuilder.create(permanentMeeting, user3Id.toString())
                  .queueId(user3Queue1)
                  .createdAt(JOINED_AT)
                  .build());

      participantService.insertMeetingParticipant(
          permanentMeetingId,
          JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false),
          currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomRepository, times(1)).getById(roomId.toString());
      verify(participantRepository, times(1))
          .getById(permanentMeetingId.toString(), user3Id.toString());
      verify(participantRepository, times(1))
          .insert(
              Participant.create(permanentMeeting, user3Id.toString())
                  .queueId(user3Queue1.toString()));
      verify(videoServerService, times(1))
          .addMeetingParticipant(
              user3Id.toString(),
              user3Queue1.toString(),
              permanentMeetingId.toString(),
              false,
              true);
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingParticipantJoined.create()
                  .meetingId(permanentMeetingId)
                  .userId(user3Id)
                  .joinedAt(JOINED_AT));
      InOrder inOrder = Mockito.inOrder(participantRepository, eventDispatcher);
      inOrder.verify(participantRepository).insert(any(Participant.class));
      inOrder
          .verify(eventDispatcher)
          .sendToUserExchange(anyList(), any(MeetingParticipantJoined.class));
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }

    @Test
    @DisplayName("It kicks the previous session if the user was already inside the meeting")
    void insertMeetingParticipant_testOkRemovePreviousSessionBeforeJoining() {
      UUID newQueue = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user2Id).queueId(newQueue);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.of(room));

      participantService.insertMeetingParticipant(
          permanentMeetingId,
          JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false),
          currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);

      verify(roomRepository, times(1)).getById(roomId.toString());
      verify(videoServerService, times(1))
          .destroyMeetingParticipant(user2Id.toString(), permanentMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(permanentMeetingId)
                  .userId(user2Id)
                  .reason(MeetingParticipantLeftReason.LEFT));
      verify(eventDispatcher, times(1))
          .sendToUserQueue(
              user2Id.toString(),
              user2Queue1.toString(),
              MeetingParticipantClashed.create().meetingId(permanentMeetingId));
      verify(participantRepository, times(1))
          .update(
              participant2Session1
                  .audioStreamOn(false)
                  .videoStreamOn(false)
                  .screenStreamOn(false)
                  .queueId(newQueue.toString()));
      verify(videoServerService, times(1))
          .addMeetingParticipant(
              user2Id.toString(), newQueue.toString(), permanentMeetingId.toString(), false, true);
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingParticipantJoined.create()
                  .meetingId(permanentMeetingId)
                  .userId(user2Id)
                  .joinedAt(participant2Session1.getCreatedAt()));
      InOrder inOrder = Mockito.inOrder(participantRepository, eventDispatcher);
      inOrder.verify(participantRepository).update(any(Participant.class));
      inOrder
          .verify(eventDispatcher)
          .sendToUserExchange(anyList(), any(MeetingParticipantJoined.class));
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }

    @Test
    @DisplayName("A new participant is counted by user type")
    void insertMeetingParticipant_countsTheNewParticipant() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.of(room));
      when(participantRepository.insert(any(Participant.class)))
          .thenReturn(
              ParticipantBuilder.create(permanentMeeting, user3Id.toString())
                  .queueId(user3Queue1)
                  .createdAt(JOINED_AT)
                  .build());
      JoinSettingsDto settings =
          JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false);

      participantService.insertMeetingParticipant(
          permanentMeetingId,
          settings,
          UserPrincipal.create(user3Id).queueId(user3Queue1).userType(UserType.INTERNAL));

      assertEquals(1.0, participantsJoined("internal"));
      assertEquals(0.0, participantsJoined("guest"));
    }

    @Test
    @DisplayName("A re-join from another device and a rejected join are not counted")
    void insertMeetingParticipant_doesNotCountClashesNorRejections() {
      UUID newQueue = UUID.randomUUID();
      permanentMeeting.participants(List.of(participant1Session1));
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.of(room));
      JoinSettingsDto settings =
          JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false);

      assertThrows(
          ConflictException.class,
          () ->
              participantService.insertMeetingParticipant(
                  permanentMeetingId,
                  settings,
                  UserPrincipal.create(user1Id).queueId(user1Queue1)));
      participantService.insertMeetingParticipant(
          permanentMeetingId, settings, UserPrincipal.create(user1Id).queueId(newQueue));
      assertThrows(
          ForbiddenException.class,
          () ->
              participantService.insertMeetingParticipant(
                  permanentMeetingId,
                  settings,
                  UserPrincipal.create(user5Id).queueId(user5Queue1)));

      assertEquals(0.0, participantsJoined("internal"));
      assertEquals(0.0, participantsJoined("guest"));
    }

    @Test
    @DisplayName(
        "If the current user is already a meeting participant, it throws a 'conflict' exception")
    void insertMeetingParticipant_testIsAlreadyMeetingParticipant() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.of(room));
      ChatsHttpException exception =
          assertThrows(
              ConflictException.class,
              () ->
                  participantService.insertMeetingParticipant(
                      permanentMeetingId,
                      JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false),
                      currentUser));

      assertEquals(Status.CONFLICT.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.CONFLICT.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals("Conflict - User is already inserted into the meeting", exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomRepository, times(1)).getById(roomId.toString());
      verifyNoMoreInteractions(roomAccess, roomRepository, meetingService);
      verifyNoInteractions(participantRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName(
        "If the current user is not part of the room associated to the meeting, it throws a"
            + " 'forbidden' exception")
    void insertMeetingParticipant_testIsNotARoomMember() {
      UserPrincipal currentUser = UserPrincipal.create(user5Id).queueId(user5Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.of(room));
      ChatsHttpException exception =
          assertThrows(
              ForbiddenException.class,
              () ->
                  participantService.insertMeetingParticipant(
                      permanentMeetingId,
                      JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false),
                      currentUser));

      assertEquals(Status.FORBIDDEN.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.FORBIDDEN.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals("Forbidden - User cannot join the meeting", exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomRepository, times(1)).getById(roomId.toString());
      verifyNoMoreInteractions(roomAccess, roomRepository, meetingService);
      verifyNoInteractions(participantRepository, videoServerService, eventDispatcher);
    }
  }

  @Nested
  @DisplayName("Insert SCHEDULED meeting participant tests")
  class InsertScheduledMeetingParticipantTests {

    @Test
    @DisplayName("A moderator can directly enter the meeting")
    void insertMeetingParticipant_moderatorOk() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(scheduledMeetingId))
          .thenReturn(Optional.of(scheduledMeeting));
      when(roomRepository.getById(scheduledRoomId.toString()))
          .thenReturn(Optional.of(scheduledRoom));
      when(participantRepository.insert(any(Participant.class)))
          .thenReturn(
              ParticipantBuilder.create(scheduledMeeting, user1Id.toString())
                  .queueId(user1Queue1)
                  .createdAt(JOINED_AT)
                  .build());

      JoinStatus meetingJoinStatus =
          participantService.insertMeetingParticipant(
              scheduledMeetingId,
              JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false),
              currentUser);

      assertEquals(JoinStatus.ACCEPTED, meetingJoinStatus);
      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);
      verify(roomRepository, times(1)).getById(scheduledRoomId.toString());
      verify(participantRepository, times(1))
          .getById(scheduledMeetingId.toString(), user1Id.toString());
      verify(participantRepository, times(1))
          .insert(
              Participant.create(scheduledMeeting, user1Id.toString())
                  .queueId(user1Queue1.toString()));
      verify(videoServerService, times(1))
          .addMeetingParticipant(
              user1Id.toString(),
              user1Queue1.toString(),
              scheduledMeetingId.toString(),
              false,
              true);
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString()),
              MeetingParticipantJoined.create()
                  .meetingId(scheduledMeetingId)
                  .userId(user1Id)
                  .joinedAt(JOINED_AT));
      InOrder inOrder = Mockito.inOrder(participantRepository, eventDispatcher);
      inOrder.verify(participantRepository).insert(any(Participant.class));
      inOrder
          .verify(eventDispatcher)
          .sendToUserExchange(anyList(), any(MeetingParticipantJoined.class));
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }

    @Test
    @DisplayName("It kicks the previous session if the user was already inside the meeting")
    void insertMeetingParticipant_testOkRemovePreviousSessionBeforeJoining() {
      UUID newQueue = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(newQueue);
      scheduledMeeting.participants(List.of(participant1Session1));
      when(meetingService.getMeetingEntity(scheduledMeetingId))
          .thenReturn(Optional.of(scheduledMeeting));
      when(roomRepository.getById(scheduledRoomId.toString()))
          .thenReturn(Optional.of(scheduledRoom));

      JoinStatus meetingJoinStatus =
          participantService.insertMeetingParticipant(
              scheduledMeetingId,
              JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false),
              currentUser);

      assertEquals(JoinStatus.ACCEPTED, meetingJoinStatus);
      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);

      verify(roomRepository, times(1)).getById(scheduledRoomId.toString());
      verify(videoServerService, times(1))
          .destroyMeetingParticipant(user1Id.toString(), scheduledMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(scheduledMeetingId)
                  .userId(user1Id)
                  .reason(MeetingParticipantLeftReason.LEFT));
      verify(eventDispatcher, times(1))
          .sendToUserQueue(
              user1Id.toString(),
              user1Queue1.toString(),
              MeetingParticipantClashed.create().meetingId(scheduledMeetingId));
      verify(participantRepository, times(1))
          .update(
              participant1Session1
                  .audioStreamOn(false)
                  .videoStreamOn(false)
                  .screenStreamOn(false)
                  .queueId(newQueue.toString()));
      verify(videoServerService, times(1))
          .addMeetingParticipant(
              user1Id.toString(), newQueue.toString(), scheduledMeetingId.toString(), false, true);
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString()),
              MeetingParticipantJoined.create()
                  .meetingId(scheduledMeetingId)
                  .userId(user1Id)
                  .joinedAt(participant1Session1.getCreatedAt()));
      InOrder inOrder = Mockito.inOrder(participantRepository, eventDispatcher);
      inOrder.verify(participantRepository).update(any(Participant.class));
      inOrder
          .verify(eventDispatcher)
          .sendToUserExchange(anyList(), any(MeetingParticipantJoined.class));
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }
  }

  @Nested
  class StaleParticipantCleanupTests {

    private static final Duration THRESHOLD = Duration.ofHours(12);

    @BeforeEach
    void claimTwoStaleParticipants() {
      when(participantRepository.claimStaleParticipants(THRESHOLD))
          .thenReturn(
              List.of(
                  new StaleParticipant(
                      permanentMeetingId.toString(), user1Id.toString(), user1Queue1.toString()),
                  new StaleParticipant(
                      permanentMeetingId.toString(), user2Id.toString(), user2Queue1.toString())));
      when(participantRepository.getByQueueId(user1Queue1.toString()))
          .thenReturn(Optional.of(participant1Session1.meeting(permanentMeeting)));
      when(participantRepository.getByQueueId(user2Queue1.toString()))
          .thenReturn(Optional.of(participant2Session1.meeting(permanentMeeting)));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.of(room));
      when(participantRepository.getByMeetingId(permanentMeetingId.toString()))
          .thenReturn(List.of(participant4Session1));
    }

    @Test
    void removesEveryClaimedParticipantThroughTheNormalLeavePath() {
      participantService.removeStaleParticipants(THRESHOLD);

      verify(videoServerService)
          .destroyMeetingParticipant(user1Id.toString(), permanentMeetingId.toString());
      verify(videoServerService)
          .destroyMeetingParticipant(user2Id.toString(), permanentMeetingId.toString());
      verify(participantRepository).remove(participant1Session1);
      verify(participantRepository).remove(participant2Session1);
    }

    @Test
    void aFailedRemovalKeepsThatParticipantAndDoesNotBlockTheNext() {
      doThrow(new VideoServerException("unreachable"))
          .when(videoServerService)
          .destroyMeetingParticipant(user1Id.toString(), permanentMeetingId.toString());

      participantService.removeStaleParticipants(THRESHOLD);

      verify(participantRepository, never()).remove(participant1Session1);
      verify(participantRepository).remove(participant2Session1);
    }
  }

  @Nested
  @DisplayName("Remove meeting participant tests")
  class RemoveMeetingParticipantTests {

    @Test
    @DisplayName("It removes the current user as meeting participant")
    void removeMeetingParticipant_testOk() {
      UserPrincipal currentUser = UserPrincipal.create(user4Id).queueId(user4Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomAccess.loadForMember(roomId, currentUser)).thenReturn(room);
      when(participantRepository.getByMeetingId(permanentMeetingId.toString()))
          .thenReturn(List.of(participant2Session1));

      participantService.removeMeetingParticipant(permanentMeetingId, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomAccess, times(1)).loadForMember(roomId, currentUser);
      verify(participantRepository, times(1)).remove(participant4Session1);
      verify(participantRepository, times(1)).getByMeetingId(permanentMeetingId.toString());
      verify(videoServerService, times(1))
          .destroyMeetingParticipant(user4Id.toString(), permanentMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(permanentMeetingId)
                  .userId(user4Id)
                  .reason(MeetingParticipantLeftReason.LEFT));
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          membersService,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }

    @Test
    @DisplayName(
        "It removes the current user as meeting participant, "
            + "if it's the last one, the meeting is also stopped")
    void removeMeetingParticipant_testOkLastParticipant() {
      UserPrincipal currentUser = UserPrincipal.create(user2Id).queueId(user2Queue1);
      when(meetingService.getMeetingEntity(meeting2Id)).thenReturn(Optional.of(meeting2));
      when(roomAccess.loadForMember(roomId, currentUser)).thenReturn(room);
      when(participantRepository.getByMeetingId(meeting2Id.toString())).thenReturn(List.of());

      participantService.removeMeetingParticipant(meeting2Id, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(meeting2Id);
      verify(roomAccess, times(1)).loadForMember(roomId, currentUser);
      verify(participantRepository, times(1)).remove(participant2Session1);
      verify(participantRepository, times(1)).getByMeetingId(meeting2Id.toString());
      verify(videoServerService, times(1))
          .destroyMeetingParticipant(user2Id.toString(), meeting2Id.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(meeting2Id)
                  .userId(user2Id)
                  .reason(MeetingParticipantLeftReason.LEFT));
      verify(meetingService, times(1)).stopMeeting(UserPrincipal.create(user2Id), meeting2Id);
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          membersService,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }

    @Test
    @DisplayName("It removes the current owner user as meeting participant from a temporary room")
    void removeMeetingParticipant_testOkRoomTemporaryAndUserIsOwner() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      scheduledMeeting.participants(List.of(participant1Session1, participant4Session1));
      when(meetingService.getMeetingEntity(scheduledMeetingId))
          .thenReturn(Optional.of(scheduledMeeting));
      scheduledRoom.subscriptions(
          List.of(
              Subscription.create(scheduledRoom, user1Id.toString()).owner(true),
              Subscription.create(scheduledRoom, user4Id.toString()).external(true)));
      when(roomAccess.loadForMember(scheduledRoomId, currentUser)).thenReturn(scheduledRoom);
      when(participantRepository.getByMeetingId(scheduledMeetingId.toString()))
          .thenReturn(List.of(participant4Session1));

      participantService.removeMeetingParticipant(scheduledMeetingId, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);
      verify(roomAccess, times(1)).loadForMember(scheduledRoomId, currentUser);
      verify(participantRepository, times(1)).remove(participant1Session1);
      verify(participantRepository, times(1)).getByMeetingId(scheduledMeetingId.toString());
      verify(videoServerService, times(1))
          .destroyMeetingParticipant(user1Id.toString(), scheduledMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user4Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(scheduledMeetingId)
                  .userId(user1Id)
                  .reason(MeetingParticipantLeftReason.LEFT));
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          membersService,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }

    @Test
    @DisplayName(
        "It removes the current external user as meeting participant from a temporary room")
    void removeMeetingParticipant_testOkRoomTemporaryAndUserIsExternal() {
      UserPrincipal currentUser = UserPrincipal.create(user4Id).queueId(user4Queue1);
      scheduledMeeting.participants(List.of(participant1Session1, participant4Session1));
      when(meetingService.getMeetingEntity(scheduledMeetingId))
          .thenReturn(Optional.of(scheduledMeeting));
      scheduledRoom.subscriptions(
          List.of(
              Subscription.create(scheduledRoom, user1Id.toString()).owner(true),
              Subscription.create(scheduledRoom, user4Id.toString()).external(true)));
      when(roomAccess.loadForMember(scheduledRoomId, currentUser)).thenReturn(scheduledRoom);
      when(participantRepository.getByMeetingId(scheduledMeetingId.toString()))
          .thenReturn(List.of(participant1Session1));

      participantService.removeMeetingParticipant(scheduledMeetingId, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);
      verify(roomAccess, times(1)).loadForMember(scheduledRoomId, currentUser);
      verify(participantRepository, times(1)).remove(participant4Session1);
      verify(participantRepository, times(1)).getByMeetingId(scheduledMeetingId.toString());
      verify(videoServerService, times(1))
          .destroyMeetingParticipant(user4Id.toString(), scheduledMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user4Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(scheduledMeetingId)
                  .userId(user4Id)
                  .reason(MeetingParticipantLeftReason.LEFT));
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          membersService,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }

    @Test
    @DisplayName(
        "It removes the current temporary user as meeting participant from a temporary room")
    void removeMeetingParticipant_testOkRoomTemporaryAndUserIsTemporary() {
      UserPrincipal currentUser = UserPrincipal.create(user4Id).queueId(user4Queue1);
      scheduledMeeting.participants(List.of(participant1Session1, participant4Session1));
      when(meetingService.getMeetingEntity(scheduledMeetingId))
          .thenReturn(Optional.of(scheduledMeeting));
      scheduledRoom.subscriptions(
          List.of(
              Subscription.create(scheduledRoom, user1Id.toString()).owner(true),
              Subscription.create(scheduledRoom, user4Id.toString()).temporary(true)));
      when(roomAccess.loadForMember(scheduledRoomId, currentUser)).thenReturn(scheduledRoom);
      when(participantRepository.getByMeetingId(scheduledMeetingId.toString()))
          .thenReturn(List.of(participant1Session1));

      participantService.removeMeetingParticipant(scheduledMeetingId, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);
      verify(roomAccess, times(1)).loadForMember(scheduledRoomId, currentUser);
      verify(participantRepository, times(1)).remove(participant4Session1);
      verify(participantRepository, times(1)).getByMeetingId(scheduledMeetingId.toString());
      verify(videoServerService, times(1))
          .destroyMeetingParticipant(user4Id.toString(), scheduledMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user4Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(scheduledMeetingId)
                  .userId(user4Id)
                  .reason(MeetingParticipantLeftReason.LEFT));
      verify(membersService, times(1)).deleteRoomMember(user4Id.toString(), scheduledRoom);
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          membersService,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }

    @Test
    @DisplayName("If the current user isn't a meeting participant, it ignores it silently")
    void removeMeetingParticipant_testIsNotMeetingParticipant() {
      UserPrincipal currentUser = UserPrincipal.create(user3Id).queueId(user3Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.removeMeetingParticipant(permanentMeetingId, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomAccess, times(1)).loadForMember(roomId, currentUser);
      verifyNoMoreInteractions(meetingService, roomAccess, roomRepository, membersService);
      verifyNoInteractions(participantRepository, videoServerService, eventDispatcher);
    }
  }

  @Nested
  @DisplayName("Kick meeting participant tests")
  class KickMeetingParticipantTests {

    @Test
    @DisplayName("A moderator kicks a participant out of the meeting")
    void kickMeetingParticipant_testOk() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomAccess.loadForOwner(roomId, currentUser)).thenReturn(room);
      when(participantRepository.getByMeetingId(permanentMeetingId.toString()))
          .thenReturn(List.of(participant1Session1, participant2Session1));

      participantService.kickMeetingParticipant(permanentMeetingId, user4Id, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomAccess, times(1)).loadForOwner(roomId, currentUser);
      verify(participantRepository, times(1)).remove(participant4Session1);
      verify(participantRepository, times(1)).getByMeetingId(permanentMeetingId.toString());
      verify(videoServerService, times(1))
          .destroyMeetingParticipant(user4Id.toString(), permanentMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(permanentMeetingId)
                  .userId(user4Id)
                  .reason(MeetingParticipantLeftReason.KICKED));
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          membersService,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }

    @Test
    @DisplayName("If the moderator isn't a meeting participant, it throws a 'not found' exception")
    void kickMeetingParticipant_testErrorModeratorIsNotMeetingParticipant() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(meeting2Id)).thenReturn(Optional.of(meeting2));
      when(roomAccess.loadForOwner(roomId, currentUser)).thenReturn(room);

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () -> participantService.kickMeetingParticipant(meeting2Id, user2Id, currentUser));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      verifyNoInteractions(
          membersService, participantRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("A moderator kicks a temporary user from a virtual room, who is removed from it")
    void kickMeetingParticipant_testOkRoomTemporaryAndUserIsTemporary() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      scheduledMeeting.participants(List.of(participant1Session1, participant4Session1));
      when(meetingService.getMeetingEntity(scheduledMeetingId))
          .thenReturn(Optional.of(scheduledMeeting));
      scheduledRoom.subscriptions(
          List.of(
              Subscription.create(scheduledRoom, user1Id.toString()).owner(true),
              Subscription.create(scheduledRoom, user4Id.toString()).temporary(true)));
      when(roomAccess.loadForOwner(scheduledRoomId, currentUser)).thenReturn(scheduledRoom);
      when(participantRepository.getByMeetingId(scheduledMeetingId.toString()))
          .thenReturn(List.of(participant1Session1));

      participantService.kickMeetingParticipant(scheduledMeetingId, user4Id, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);
      verify(roomAccess, times(1)).loadForOwner(scheduledRoomId, currentUser);
      verify(participantRepository, times(1)).remove(participant4Session1);
      verify(participantRepository, times(1)).getByMeetingId(scheduledMeetingId.toString());
      verify(videoServerService, times(1))
          .destroyMeetingParticipant(user4Id.toString(), scheduledMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user4Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(scheduledMeetingId)
                  .userId(user4Id)
                  .reason(MeetingParticipantLeftReason.KICKED));
      verify(membersService, times(1))
          .deleteRoomMember(user4Id.toString(), scheduledRoom, user1Id.toString());
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          membersService,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }

    @Test
    @DisplayName("If the current user isn't a moderator, it throws a 'forbidden' exception")
    void kickMeetingParticipant_testErrorUserIsNotAModerator() {
      UserPrincipal currentUser = UserPrincipal.create(user2Id).queueId(user2Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomAccess.loadForOwner(roomId, currentUser))
          .thenThrow(
              new ForbiddenException(
                  String.format(
                      "User '%s' is not an owner of room '%s'", currentUser.getId(), roomId)));

      ChatsHttpException exception =
          assertThrows(
              ForbiddenException.class,
              () ->
                  participantService.kickMeetingParticipant(
                      permanentMeetingId, user4Id, currentUser));

      assertEquals(Status.FORBIDDEN.getStatusCode(), exception.getHttpStatusCode());
      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomAccess, times(1)).loadForOwner(roomId, currentUser);
      verifyNoMoreInteractions(meetingService, roomAccess, roomRepository);
      verifyNoInteractions(
          membersService, participantRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If the moderator tries to kick itself, it throws a 'bad request' exception")
    void kickMeetingParticipant_testErrorKickItself() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomAccess.loadForOwner(roomId, currentUser)).thenReturn(room);

      ChatsHttpException exception =
          assertThrows(
              BadRequestException.class,
              () ->
                  participantService.kickMeetingParticipant(
                      permanentMeetingId, user1Id, currentUser));

      assertEquals(Status.BAD_REQUEST.getStatusCode(), exception.getHttpStatusCode());
      verifyNoInteractions(
          membersService, participantRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If the user isn't a meeting participant, it throws a 'not found' exception")
    void kickMeetingParticipant_testErrorIsNotMeetingParticipant() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomAccess.loadForOwner(roomId, currentUser)).thenReturn(room);

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.kickMeetingParticipant(
                      permanentMeetingId, user3Id, currentUser));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      verifyNoInteractions(
          membersService, participantRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If the removal fails, the kicked user isn't notified")
    void kickMeetingParticipant_testErrorRemovalFails() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomAccess.loadForOwner(roomId, currentUser)).thenReturn(room);
      doThrow(new VideoServerException("destroy failed"))
          .when(videoServerService)
          .destroyMeetingParticipant(user4Id.toString(), permanentMeetingId.toString());

      assertThrows(
          VideoServerException.class,
          () ->
              participantService.kickMeetingParticipant(permanentMeetingId, user4Id, currentUser));

      verify(participantRepository, never()).remove(any());
      verifyNoInteractions(eventDispatcher);
    }

    @Test
    @DisplayName("If the meeting is a one-to-one, it throws a 'bad request' exception")
    void kickMeetingParticipant_testErrorOneToOneMeeting() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      Room oneToOneRoom = Room.create();
      oneToOneRoom
          .id(roomId.toString())
          .type(RoomType.ONE_TO_ONE)
          .subscriptions(
              List.of(
                  Subscription.create(oneToOneRoom, user1Id.toString()).owner(true),
                  Subscription.create(oneToOneRoom, user4Id.toString()).owner(true)));
      when(roomAccess.loadForOwner(roomId, currentUser)).thenReturn(oneToOneRoom);

      ChatsHttpException exception =
          assertThrows(
              BadRequestException.class,
              () ->
                  participantService.kickMeetingParticipant(
                      permanentMeetingId, user4Id, currentUser));

      assertEquals(Status.BAD_REQUEST.getStatusCode(), exception.getHttpStatusCode());
      verifyNoInteractions(
          membersService, participantRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If the meeting doesn't exist, it throws a 'not found' exception")
    void kickMeetingParticipant_testErrorMeetingNotExists() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.kickMeetingParticipant(
                      permanentMeetingId, user4Id, currentUser));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      verifyNoInteractions(
          roomAccess,
          roomRepository,
          membersService,
          participantRepository,
          videoServerService,
          eventDispatcher);
    }
  }

  @Nested
  @DisplayName("Enable video stream tests")
  class EnableVideoStreamTests {

    @Test
    @DisplayName("It enables the video stream for the current user")
    void enableVideoStream_testOkEnableWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateMediaStream(
          permanentMeetingId,
          MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true).sdp("sdp"),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(participantRepository, times(1))
          .update(
              ParticipantBuilder.create(Meeting.create(), user1Id.toString())
                  .queueId(user1Queue1)
                  .videoStreamOn(true)
                  .screenStreamOn(false)
                  .audioStreamOn(false)
                  .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .updatedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .build());
      verify(videoServerService, times(1))
          .updateMediaStream(
              user1Id.toString(),
              permanentMeetingId.toString(),
              MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true).sdp("sdp"));

      verifyNoMoreInteractions(meetingService, participantRepository, videoServerService);
      verifyNoInteractions(eventDispatcher, roomAccess, roomRepository);
    }

    @Test
    @DisplayName("If video stream is already enabled for the current user, correctly it ignores")
    void enableVideoStream_testOkVideoStreamAlreadyEnabledWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateMediaStream(
          permanentMeetingId,
          MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true).sdp("sdp"),
          UserPrincipal.create(user4Id).queueId(user4Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it throws a 'not found' exception")
    void enableVideoStream_testErrorMeetingNotExists() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateMediaStream(
                      permanentMeetingId,
                      MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true).sdp("sdp"),
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }
  }

  @Nested
  @DisplayName("Disable video stream tests")
  class DisableVideoStreamTests {

    @Test
    @DisplayName("It disables the video stream for the current user")
    void disableVideoStream_testOkDisableWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateMediaStream(
          permanentMeetingId,
          MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(false),
          UserPrincipal.create(user4Id).queueId(user4Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(participantRepository, times(1))
          .update(
              ParticipantBuilder.create(Meeting.create(), user4Id.toString())
                  .queueId(user4Queue1)
                  .videoStreamOn(false)
                  .audioStreamOn(true)
                  .screenStreamOn(true)
                  .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .updatedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .build());
      verify(videoServerService, times(1))
          .updateMediaStream(
              user4Id.toString(),
              permanentMeetingId.toString(),
              MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(false));
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingMediaStreamChanged.create()
                  .meetingId(permanentMeetingId)
                  .userId(user4Id)
                  .mediaType(MediaType.VIDEO)
                  .active(false));
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName(
        "If video stream is already disabled for the current session, correctly it ignores")
    void disableVideoStream_testOkVideoStreamAlreadyDisabledWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateMediaStream(
          permanentMeetingId,
          MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(false),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName(
        "If the requested user isn't in the meeting participants, it throws a 'not found'"
            + " exception")
    void disableVideoStream_testErrorSessionNotFoundInMeetingParticipants() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateMediaStream(
                      permanentMeetingId,
                      MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(false),
                      UserPrincipal.create(user3Id).queueId(user3Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Not Found - User '%s' not found into meeting '%s'", user3Id, permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it throws a 'not found' exception")
    void disableVideoStream_testErrorMeetingNotExists() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateMediaStream(
                      permanentMeetingId,
                      MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(false),
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }
  }

  @Nested
  @DisplayName("Enable audio stream tests")
  class EnableAudioStreamTests {

    private final boolean hasAudioStreamOn = true;

    @Test
    @DisplayName("It enables the audio stream for the current session")
    void enableAudioStream_testOkEnableWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateAudioStream(
          permanentMeetingId,
          AudioStreamSettingsDto.create().enabled(hasAudioStreamOn),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(participantRepository, times(1))
          .update(
              ParticipantBuilder.create(Meeting.create(), user1Id.toString())
                  .queueId(user1Queue1)
                  .audioStreamOn(hasAudioStreamOn)
                  .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .updatedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .build());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingAudioStreamChanged.create()
                  .meetingId(permanentMeetingId)
                  .userId(user1Id)
                  .active(true));
      verify(videoServerService, times(1))
          .updateAudioStream(user1Id.toString(), permanentMeetingId.toString(), true);

      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName("If audio stream is already enabled for the current session, correctly it ignores")
    void enableAudioStream_testOkAudioStreamAlreadyEnabledWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateAudioStream(
          permanentMeetingId,
          AudioStreamSettingsDto.create().enabled(hasAudioStreamOn),
          UserPrincipal.create(user4Id).queueId(user4Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName(
        "If the current session is not the requested session, it throws a 'bad request' exception")
    void enableAudioStream_testErrorEnableWithSessionDifferentToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              BadRequestException.class,
              () ->
                  participantService.updateAudioStream(
                      permanentMeetingId,
                      AudioStreamSettingsDto.create()
                          .userToModerate(user2Id.toString())
                          .enabled(hasAudioStreamOn),
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.BAD_REQUEST.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.BAD_REQUEST.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Bad Request - User '%s' cannot perform this action for user '%s'", user1Id, user2Id),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName(
        "If the requested session isn't in the meeting participants, it throws a 'not found'"
            + " exception")
    void enableAudioStream_testErrorSessionNotFoundInMeetingParticipants() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateAudioStream(
                      permanentMeetingId,
                      AudioStreamSettingsDto.create()
                          .userToModerate(user3Id.toString())
                          .enabled(hasAudioStreamOn),
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Not Found - User '%s' not found into meeting '%s'", user3Id, permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it throws a 'not found' exception")
    void enableAudioStream_testErrorMeetingNotExists() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateAudioStream(
                      permanentMeetingId,
                      AudioStreamSettingsDto.create()
                          .userToModerate(user3Id.toString())
                          .enabled(hasAudioStreamOn),
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }
  }

  @Nested
  @DisplayName("Disable audio stream tests")
  class DisableAudioStreamTests {

    private final boolean hasAudioStreamOn = false;

    @Test
    @DisplayName("It disables the audio stream for the current user")
    void disableAudioStream_testOkDisableWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateAudioStream(
          permanentMeetingId,
          AudioStreamSettingsDto.create().enabled(hasAudioStreamOn),
          UserPrincipal.create(user4Id).queueId(user4Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(participantRepository, times(1))
          .update(
              ParticipantBuilder.create(Meeting.create(), user4Id.toString())
                  .queueId(user4Queue1)
                  .audioStreamOn(hasAudioStreamOn)
                  .videoStreamOn(true)
                  .screenStreamOn(true)
                  .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .updatedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .build());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingAudioStreamChanged.create()
                  .meetingId(permanentMeetingId)
                  .userId(user4Id)
                  .active(false));
      verify(videoServerService, times(1))
          .updateAudioStream(user4Id.toString(), permanentMeetingId.toString(), false);
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName("If audio stream is already disabled for the current user, correctly it ignores")
    void disableAudioStream_testOkAudioStreamAlreadyDisabledWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateAudioStream(
          permanentMeetingId,
          AudioStreamSettingsDto.create().enabled(hasAudioStreamOn),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName("It disables the audio stream for another user")
    void disableAudioStream_testOkDisableWithAnotherSession() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateAudioStream(
          permanentMeetingId,
          AudioStreamSettingsDto.create()
              .userToModerate(user4Id.toString())
              .enabled(hasAudioStreamOn),
          currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomAccess, times(1)).requireOwner(roomId, currentUser);
      verify(participantRepository, times(1))
          .update(
              ParticipantBuilder.create(Meeting.create(), user4Id.toString())
                  .queueId(user4Queue1)
                  .audioStreamOn(false)
                  .videoStreamOn(true)
                  .screenStreamOn(true)
                  .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .updatedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .build());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingAudioStreamChanged.create()
                  .meetingId(permanentMeetingId)
                  .moderatorId(user1Id)
                  .userId(user4Id)
                  .active(false));
      verify(videoServerService, times(1))
          .updateAudioStream(user4Id.toString(), permanentMeetingId.toString(), false);
      verifyNoMoreInteractions(
          meetingService,
          roomAccess,
          roomRepository,
          participantRepository,
          eventDispatcher,
          videoServerService);
    }

    @Test
    @DisplayName("If audio stream is already disabled for another user, correctly it ignores")
    void disableAudioStream_testOkAudioStreamAlreadyDisabledWithAnotherSession() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateAudioStream(
          permanentMeetingId,
          AudioStreamSettingsDto.create()
              .userToModerate(user2Id.toString())
              .enabled(hasAudioStreamOn),
          currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomAccess, times(1)).requireOwner(roomId, currentUser);
      verifyNoMoreInteractions(meetingService, roomAccess, roomRepository);
      verifyNoInteractions(participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName(
        "If the requested user isn't in the meeting participants, it throws a 'not found'"
            + " exception")
    void disableAudioStream_testErrorSessionNotFoundInMeetingParticipants() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateAudioStream(
                      permanentMeetingId,
                      AudioStreamSettingsDto.create()
                          .userToModerate(user3Id.toString())
                          .enabled(hasAudioStreamOn),
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Not Found - User '%s' not found into meeting '%s'", user3Id, permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it throws a 'not found' exception")
    void disableAudioStream_testErrorMeetingNotExists() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateAudioStream(
                      permanentMeetingId,
                      AudioStreamSettingsDto.create()
                          .userToModerate(user3Id.toString())
                          .enabled(hasAudioStreamOn),
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName(
        "If the user who performed the action isn't a moderator, it throws a 'forbidden' exception")
    void disableAudioStream_testErrorUserIsNotAModerator() {
      UserPrincipal user = UserPrincipal.create(user2Id).queueId(user2Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      doThrow(
              new ForbiddenException(
                  String.format("User '%s' is not an owner of room '%s'", user.getId(), roomId)))
          .when(roomAccess)
          .requireOwner(roomId, user);

      ChatsHttpException exception =
          assertThrows(
              ForbiddenException.class,
              () ->
                  participantService.updateAudioStream(
                      permanentMeetingId,
                      AudioStreamSettingsDto.create()
                          .userToModerate(user4Id.toString())
                          .enabled(hasAudioStreamOn),
                      user));

      assertEquals(Status.FORBIDDEN.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.FORBIDDEN.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Forbidden - User '%s' is not an owner of room '%s'", user.getId(), roomId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verify(roomAccess, times(1)).requireOwner(roomId, user);
      verifyNoInteractions(participantRepository, eventDispatcher, videoServerService);
    }
  }

  @Nested
  @DisplayName("Enable screen stream tests")
  class EnableScreenStreamTests {

    @Test
    @DisplayName("It enables the screen stream for the current user")
    void enableScreenStream_testOkEnableWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateMediaStream(
          permanentMeetingId,
          MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(true).sdp("sdp"),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(participantRepository, times(1))
          .update(
              ParticipantBuilder.create(Meeting.create(), user1Id.toString())
                  .queueId(user1Queue1)
                  .screenStreamOn(true)
                  .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .updatedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .build());
      verify(videoServerService, times(1))
          .updateMediaStream(
              user1Id.toString(),
              permanentMeetingId.toString(),
              MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(true).sdp("sdp"));

      verifyNoMoreInteractions(meetingService, participantRepository, videoServerService);
      verifyNoInteractions(eventDispatcher, roomAccess, roomRepository);
    }

    @Test
    @DisplayName("If screen stream is already enabled for the current user, correctly it ignores")
    void enableScreenStream_testOkScreenStreamAlreadyEnabledWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateMediaStream(
          permanentMeetingId,
          MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(true).sdp("sdp"),
          UserPrincipal.create(user4Id).queueId(user4Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName(
        "If the requested user isn't in the meeting participants, it throws a 'not found'"
            + " exception")
    void enableScreenStream_testErrorSessionNotFoundInMeetingParticipants() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateMediaStream(
                      permanentMeetingId,
                      MediaStreamSettingsDto.create()
                          .type(TypeEnum.SCREEN)
                          .enabled(true)
                          .sdp("sdp"),
                      UserPrincipal.create(user3Id).queueId(user3Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Not Found - User '%s' not found into meeting '%s'", user3Id, permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it throws a 'not found' exception")
    void enableScreenStream_testErrorMeetingNotExists() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateMediaStream(
                      permanentMeetingId,
                      MediaStreamSettingsDto.create()
                          .type(TypeEnum.SCREEN)
                          .enabled(true)
                          .sdp("sdp"),
                      UserPrincipal.create(user3Id).queueId(user3Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }
  }

  @Nested
  @DisplayName("Disable screen stream tests")
  class DisableScreenStreamTests {

    @Test
    @DisplayName("It disables the screen stream for the current user")
    void disableScreenStream_testOkDisableWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateMediaStream(
          permanentMeetingId,
          MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(false),
          UserPrincipal.create(user4Id).queueId(user4Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(participantRepository, times(1))
          .update(
              ParticipantBuilder.create(Meeting.create(), user4Id.toString())
                  .queueId(user4Queue1)
                  .screenStreamOn(false)
                  .audioStreamOn(true)
                  .videoStreamOn(true)
                  .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .updatedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .build());
      verify(videoServerService, times(1))
          .updateMediaStream(
              user4Id.toString(),
              permanentMeetingId.toString(),
              MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(false));
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingMediaStreamChanged.create()
                  .meetingId(permanentMeetingId)
                  .userId(user4Id)
                  .mediaType(MediaType.SCREEN)
                  .active(false));
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName("If screen stream is already disabled for the current user, correctly it ignores")
    void disableScreenStream_testOkScreenStreamAlreadyDisabledWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateMediaStream(
          permanentMeetingId,
          MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(false),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName(
        "If the requested user isn't in the meeting participants, it throws a 'not found'"
            + " exception")
    void disableScreenStream_testErrorSessionNotFoundInMeetingParticipants() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateMediaStream(
                      permanentMeetingId,
                      MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(false),
                      UserPrincipal.create(user3Id).queueId(user3Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Not Found - User '%s' not found into meeting '%s'", user3Id, permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it throws a 'not found' exception")
    void disableScreenStream_testErrorMeetingNotExists() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateMediaStream(
                      permanentMeetingId,
                      MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(false),
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }
  }

  @Nested
  @DisplayName("Raise hand tests")
  class RaiseHandTests {

    @Test
    @DisplayName("It raises the hand for the current user")
    void raiseHand_testOk() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      OffsetDateTime dateTime = OffsetDateTime.now(clock);
      when(participantRepository.setHandRaised(any(Participant.class), eq(true)))
          .thenAnswer(i -> i.<Participant>getArgument(0).handRaisedAt(dateTime));
      when(participantRepository.getHandRaisedByMeetingId(permanentMeetingId.toString()))
          .thenReturn(
              List.of(
                  Participant.create(permanentMeeting, user1Id.toString()).handRaisedAt(dateTime)));

      participantService.updateHandStatus(
          permanentMeetingId,
          HandStatusDto.create().raised(true),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(participantRepository, times(1)).setHandRaised(participant1Session1, true);
      verify(participantRepository, times(1))
          .getHandRaisedByMeetingId(permanentMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingParticipantHandRaised.create()
                  .meetingId(permanentMeetingId)
                  .userId(user1Id)
                  .raised(true)
                  .handRaisedAt(dateTime));
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingParticipantHandRaisedList.create()
                  .meetingId(permanentMeetingId)
                  .participants(List.of(user1Id)));
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName("It tries to raise the hand already raised for the current user")
    void raiseHand_testOkAlreadyRaised() {
      permanentMeeting.participants(
          List.of(
              participant1Session1.handRaisedAt(OffsetDateTime.now(clock)),
              participant2Session1,
              participant4Session1));

      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateHandStatus(
          permanentMeetingId,
          HandStatusDto.create().raised(true),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName("It raises the hand for the current user after another one who already raised it")
    void raiseHand_testOkAfterAnotherOne() {
      permanentMeeting.participants(
          List.of(
              participant1Session1.handRaisedAt(OffsetDateTime.parse("2022-01-01T10:00:00Z")),
              participant2Session1,
              participant4Session1));

      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      OffsetDateTime dateTime = OffsetDateTime.now(clock);
      when(participantRepository.setHandRaised(any(Participant.class), eq(true)))
          .thenAnswer(i -> i.<Participant>getArgument(0).handRaisedAt(dateTime));
      when(participantRepository.getHandRaisedByMeetingId(permanentMeetingId.toString()))
          .thenReturn(
              List.of(
                  Participant.create(permanentMeeting, user1Id.toString())
                      .handRaisedAt(OffsetDateTime.parse("2022-01-01T10:00:00Z")),
                  Participant.create(permanentMeeting, user2Id.toString()).handRaisedAt(dateTime)));

      participantService.updateHandStatus(
          permanentMeetingId,
          HandStatusDto.create().raised(true),
          UserPrincipal.create(user2Id).queueId(user2Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(participantRepository, times(1)).setHandRaised(participant2Session1, true);
      verify(participantRepository, times(1))
          .getHandRaisedByMeetingId(permanentMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingParticipantHandRaised.create()
                  .meetingId(permanentMeetingId)
                  .userId(user2Id)
                  .raised(true)
                  .handRaisedAt(dateTime));
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingParticipantHandRaisedList.create()
                  .meetingId(permanentMeetingId)
                  .participants(List.of(user1Id, user2Id)));
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName("It stops raising the hand for the current user")
    void stopRaisingHand_testOk() {
      permanentMeeting.participants(
          List.of(
              participant1Session1.handRaisedAt(OffsetDateTime.now(clock)),
              participant2Session1,
              participant4Session1));

      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(participantRepository.getHandRaisedByMeetingId(permanentMeetingId.toString()))
          .thenReturn(List.of());

      participantService.updateHandStatus(
          permanentMeetingId,
          HandStatusDto.create().raised(false),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(participantRepository, times(1)).setHandRaised(participant1Session1, false);
      verify(participantRepository, times(1))
          .getHandRaisedByMeetingId(permanentMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingParticipantHandRaised.create()
                  .meetingId(permanentMeetingId)
                  .userId(user1Id)
                  .raised(false));
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingParticipantHandRaisedList.create()
                  .meetingId(permanentMeetingId)
                  .participants(List.of()));
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName("It stop raising the hand for the current user after others who raised it")
    void stopRaisingHAnd_testOkAfterOthersWhoRaised() {
      permanentMeeting.participants(
          List.of(
              participant1Session1.handRaisedAt(OffsetDateTime.parse("2022-01-01T11:58+01:00")),
              participant2Session1.handRaisedAt(OffsetDateTime.parse("2022-01-01T12:00+01:00")),
              participant4Session1.handRaisedAt(OffsetDateTime.parse("2022-01-01T12:02+01:00"))));

      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(participantRepository.getHandRaisedByMeetingId(permanentMeetingId.toString()))
          .thenReturn(
              List.of(
                  Participant.create(permanentMeeting, user1Id.toString())
                      .handRaisedAt(OffsetDateTime.parse("2022-01-01T11:58+01:00")),
                  Participant.create(permanentMeeting, user2Id.toString())
                      .handRaisedAt(OffsetDateTime.parse("2022-01-01T12:00+01:00"))));

      participantService.updateHandStatus(
          permanentMeetingId,
          HandStatusDto.create().raised(false),
          UserPrincipal.create(user4Id).queueId(user4Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(participantRepository, times(1)).setHandRaised(participant4Session1, false);
      verify(participantRepository, times(1))
          .getHandRaisedByMeetingId(permanentMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingParticipantHandRaised.create()
                  .meetingId(permanentMeetingId)
                  .userId(user4Id)
                  .raised(false));
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingParticipantHandRaisedList.create()
                  .meetingId(permanentMeetingId)
                  .participants(List.of(user1Id, user2Id)));
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName(
        "It tries to stop raising the hand but the hand is not raised for the current user")
    void stopRaisingHand_testOkAlreadyNotRaised() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateHandStatus(
          permanentMeetingId,
          HandStatusDto.create().raised(false),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName("It stops raising the hand for another user if requester is a moderator")
    void stopRaisingHand_testModeratorOk() {
      permanentMeeting.participants(
          List.of(
              participant1Session1,
              participant2Session1,
              participant4Session1.handRaisedAt(OffsetDateTime.now(clock))));

      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(participantRepository.getHandRaisedByMeetingId(permanentMeetingId.toString()))
          .thenReturn(List.of());

      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      participantService.updateHandStatus(
          permanentMeetingId,
          HandStatusDto.create().raised(false).userToModerate(user4Id.toString()),
          currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomAccess, times(1)).requireOwner(roomId, currentUser);
      verify(participantRepository, times(1)).setHandRaised(participant4Session1, false);
      verify(participantRepository, times(1))
          .getHandRaisedByMeetingId(permanentMeetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingParticipantHandRaised.create()
                  .meetingId(permanentMeetingId)
                  .moderatorId(user1Id)
                  .userId(user4Id)
                  .raised(false));
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingParticipantHandRaisedList.create()
                  .meetingId(permanentMeetingId)
                  .participants(List.of()));
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoMoreInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName(
        "If the user tries to raise hand for another user but the requester isn't a moderator, it"
            + " throws a 'bad-request' exception")
    void stopRaisingHand_testErrorRaiseHandForAnotherUser() {
      permanentMeeting.participants(
          List.of(participant1Session1, participant2Session1, participant4Session1));

      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);

      ChatsHttpException exception =
          assertThrows(
              BadRequestException.class,
              () ->
                  participantService.updateHandStatus(
                      permanentMeetingId,
                      HandStatusDto.create().raised(true).userToModerate(user4Id.toString()),
                      currentUser));

      assertEquals(Status.BAD_REQUEST.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.BAD_REQUEST.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Bad Request - User '%s' cannot perform this action for user '%s'", user1Id, user4Id),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);

      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoMoreInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName(
        "If the user who performed the action isn't a moderator, it throws a 'forbidden' exception")
    void stopRaisingHand_testErrorUserIsNotModerator() {
      permanentMeeting.participants(
          List.of(
              participant1Session1,
              participant2Session1,
              participant4Session1.handRaisedAt(OffsetDateTime.now(clock))));

      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      UserPrincipal currentUser = UserPrincipal.create(user2Id).queueId(user2Queue1);
      doThrow(
              new ForbiddenException(
                  String.format(
                      "User '%s' is not an owner of room '%s'", currentUser.getId(), roomId)))
          .when(roomAccess)
          .requireOwner(roomId, currentUser);

      ChatsHttpException exception =
          assertThrows(
              ForbiddenException.class,
              () ->
                  participantService.updateHandStatus(
                      permanentMeetingId,
                      HandStatusDto.create().raised(false).userToModerate(user4Id.toString()),
                      currentUser));

      assertEquals(Status.FORBIDDEN.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.FORBIDDEN.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Forbidden - User '%s' is not an owner of room '%s'", user2Id, roomId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomAccess, times(1)).requireOwner(roomId, currentUser);

      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoMoreInteractions(roomAccess, roomRepository);
    }

    @Test
    @DisplayName("If the requester is not a meeting participant, it throws a 'not found' exception")
    void raiseHand_testErrorUserIsNotMeetingParticipant() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateHandStatus(
                      permanentMeetingId,
                      HandStatusDto.create().raised(true),
                      UserPrincipal.create(user3Id).queueId(user3Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Not Found - User '%s' not found into meeting '%s'", user3Id, permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it throws a 'not found' exception")
    void raiseHand_testErrorMeetingNotExists() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateHandStatus(
                      permanentMeetingId,
                      HandStatusDto.create().raised(true),
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, participantRepository, eventDispatcher, videoServerService);
    }
  }

  @Nested
  @DisplayName("Ice restart audio tests")
  class IceRestartAudioTests {

    @Test
    @DisplayName("It triggers ice restart for the audio stream for the current user")
    void iceRestartAudio_testOk() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      permanentMeeting.participants(
          List.of(participant1Session1, participant2Session1, participant4Session1));

      participantService.iceRestartAudio(
          permanentMeetingId, "sdp", UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(videoServerService, times(1))
          .iceRestartAudio(user1Id.toString(), permanentMeetingId.toString(), "sdp");
      verifyNoMoreInteractions(meetingService, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository, participantRepository, eventDispatcher);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it throws a 'not found' exception")
    void iceRestartAudio_testErrorMeetingNotExists() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.iceRestartAudio(
                      permanentMeetingId,
                      "sdp",
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, videoServerService, participantRepository, eventDispatcher);
    }

    @Test
    @DisplayName("If the requester is not a meeting participant, it throws a 'not found' exception")
    void iceRestartVideo_testErrorUserIsNotMeetingParticipant() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.iceRestartAudio(
                      permanentMeetingId,
                      "sdp",
                      UserPrincipal.create(user3Id).queueId(user3Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Not Found - User '%s' not found into meeting '%s'", user3Id, permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess,
          roomRepository,
          videoServerService,
          participantRepository,
          eventDispatcher,
          videoServerService);
    }
  }

  @Nested
  @DisplayName("Ice restart video tests")
  class IceRestartVideoTests {

    @Test
    @DisplayName("It triggers ice restart for the video stream for the current user")
    void iceRestartVideo_testOk() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      permanentMeeting.participants(
          List.of(participant1Session1, participant2Session1, participant4Session1));

      participantService.iceRestartVideo(
          permanentMeetingId, "sdp", UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(videoServerService, times(1))
          .iceRestartVideo(user1Id.toString(), permanentMeetingId.toString(), "sdp");
      verifyNoMoreInteractions(meetingService, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository, participantRepository, eventDispatcher);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it throws a 'not found' exception")
    void iceRestartVideo_testErrorMeetingNotExists() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.iceRestartVideo(
                      permanentMeetingId,
                      "sdp",
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, videoServerService, participantRepository, eventDispatcher);
    }

    @Test
    @DisplayName("If the requester is not a meeting participant, it throws a 'not found' exception")
    void iceRestartVideo_testErrorUserIsNotMeetingParticipant() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.iceRestartVideo(
                      permanentMeetingId,
                      "sdp",
                      UserPrincipal.create(user3Id).queueId(user3Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Not Found - User '%s' not found into meeting '%s'", user3Id, permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess,
          roomRepository,
          videoServerService,
          participantRepository,
          eventDispatcher,
          videoServerService);
    }
  }

  @Nested
  @DisplayName("Ice restart screen tests")
  class IceRestartScreenTests {

    @Test
    @DisplayName("It triggers ice restart for the screen stream for the current user")
    void iceRestartScreen_testOk() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      permanentMeeting.participants(
          List.of(participant1Session1, participant2Session1, participant4Session1));

      participantService.iceRestartScreen(
          permanentMeetingId, "sdp", UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(videoServerService, times(1))
          .iceRestartScreen(user1Id.toString(), permanentMeetingId.toString(), "sdp");
      verifyNoMoreInteractions(meetingService, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository, participantRepository, eventDispatcher);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it throws a 'not found' exception")
    void iceRestartScreen_testErrorMeetingNotExists() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.iceRestartScreen(
                      permanentMeetingId,
                      "sdp",
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess, roomRepository, videoServerService, participantRepository, eventDispatcher);
    }

    @Test
    @DisplayName("If the requester is not a meeting participant, it throws a 'not found' exception")
    void iceRestartScreen_testErrorUserIsNotMeetingParticipant() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.iceRestartScreen(
                      permanentMeetingId,
                      "sdp",
                      UserPrincipal.create(user3Id).queueId(user3Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Not Found - User '%s' not found into meeting '%s'", user3Id, permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(
          roomAccess,
          roomRepository,
          videoServerService,
          participantRepository,
          eventDispatcher,
          videoServerService);
    }
  }

  @Nested
  @DisplayName("Get meeting participants tests")
  class GetMeetingParticipantsTests {

    @Test
    @DisplayName("Get meeting participants by queueId  successfully")
    void getByQueueId_testOk() {
      when(participantRepository.getByQueueId(user1Queue1.toString()))
          .thenReturn(Optional.of(participant1Session1));

      Optional<Participant> participantOpt = participantService.getByQueueId(user1Queue1);

      assertTrue(participantOpt.isPresent());
      assertEquals(participant1Session1, participantOpt.get());

      verify(participantRepository, times(1)).getByQueueId(user1Queue1.toString());
      verifyNoMoreInteractions(participantRepository);
      verifyNoInteractions(
          meetingService, roomAccess, roomRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName("Get meeting participants by queueId with not existing session")
    void getByQueueId_testErrorNotExistingSession() {
      when(participantRepository.getByQueueId(user3Queue1.toString())).thenReturn(Optional.empty());

      Optional<Participant> participantOpt = participantService.getByQueueId(user3Queue1);

      assertFalse(participantOpt.isPresent());

      verify(participantRepository, times(1)).getByQueueId(user3Queue1.toString());
      verifyNoMoreInteractions(participantRepository);
      verifyNoInteractions(
          meetingService, roomAccess, roomRepository, eventDispatcher, videoServerService);
    }
  }

  @Nested
  @DisplayName("Update participant by queue id tests")
  class UpdateParticipantQueueIdTests {

    @Test
    @DisplayName("It updates the participant queue id successfully")
    void updateParticipantQueueId_testOk() {
      when(participantRepository.getById(permanentMeetingId.toString(), user1Id.toString()))
          .thenReturn(Optional.of(participant1Session1));

      participantService.updateParticipantQueueId(user1Id, permanentMeetingId, user2Queue1);

      verify(participantRepository, times(1))
          .getById(permanentMeetingId.toString(), user1Id.toString());
      verify(participantRepository, times(1))
          .update(participant1Session1.queueId(user2Queue1.toString()));
      verifyNoMoreInteractions(participantRepository);
      verifyNoInteractions(
          meetingService, roomAccess, roomRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName("It tries to update the participant queue id but the participant doesn't exist")
    void updateParticipantQueueId_testErrorParticipantNotExists() {
      when(participantRepository.getById(permanentMeetingId.toString(), user3Id.toString()))
          .thenReturn(Optional.empty());

      NotFoundException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.updateParticipantQueueId(
                      user3Id, permanentMeetingId, user2Queue1));
      assertEquals(
          String.format(
              "Not Found - Participant '%s' not found in meeting '%s'",
              user3Id, permanentMeetingId),
          exception.getMessage());

      verify(participantRepository, times(1))
          .getById(permanentMeetingId.toString(), user3Id.toString());
      verifyNoMoreInteractions(participantRepository);
      verifyNoInteractions(
          meetingService, roomAccess, roomRepository, eventDispatcher, videoServerService);
    }
  }

  @Nested
  @DisplayName("Update subscribed media quality tests")
  class UpdateSubscribedMediaQualityTests {

    @Test
    @DisplayName("Delegates to videoServerService for video type")
    void updateSubscribedMediaQuality_testOkVideo() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateSubscribedMediaQuality(
          permanentMeetingId,
          MediaQualityRequestDto.create()
              .userId(user2Id.toString())
              .type(MediaQualityRequestDto.TypeEnum.VIDEO)
              .mid("0")
              .substream(1)
              .temporal(2),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(videoServerService, times(1))
          .configureSubscribedStream(user1Id.toString(), permanentMeetingId.toString(), "0", 1, 2);
      verifyNoMoreInteractions(meetingService, videoServerService);
      verifyNoInteractions(roomAccess, roomRepository, participantRepository, eventDispatcher);
    }
  }

  @Nested
  @DisplayName("Relay uplink status tests")
  class RelayUplinkStatusTests {

    @Test
    @DisplayName("Broadcast dispatches distinct participant recipients")
    void relayUplinkStatus_broadcast_dedupRecipients() {
      Meeting meeting =
          Meeting.create()
              .id(permanentMeetingId.toString())
              .participants(
                  List.of(
                      Participant.create().userId(user1Id.toString()),
                      Participant.create().userId(user1Id.toString()),
                      Participant.create().userId(user2Id.toString())));
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.of(meeting));

      participantService.relayUplinkStatus(
          permanentMeetingId.toString(),
          java.math.BigDecimal.valueOf(7.5),
          1700000000000L,
          null,
          user1Id.toString(),
          null,
          null);

      ArgumentCaptor<List<String>> recipientsCaptor = ArgumentCaptor.forClass(List.class);
      verify(eventDispatcher, times(1)).sendToUserExchange(recipientsCaptor.capture(), any());
      List<String> recipients = recipientsCaptor.getValue();
      assertEquals(2, recipients.size());
      assertTrue(recipients.containsAll(List.of(user1Id.toString(), user2Id.toString())));
    }

    @Test
    @DisplayName("Unicast to a participant dispatches only to the target user")
    void relayUplinkStatus_unicast_toParticipant() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.relayUplinkStatus(
          permanentMeetingId.toString(),
          null,
          1700000000000L,
          user2Id.toString(),
          user1Id.toString(),
          null,
          null);

      verify(eventDispatcher, times(1)).sendToUserExchange(eq(user2Id.toString()), any());
      verify(eventDispatcher, never()).sendToUserExchange(anyList(), any());
    }

    @Test
    @DisplayName("Unicast to a non-participant dispatches nothing")
    void relayUplinkStatus_unicast_toNonParticipant_noDispatch() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.relayUplinkStatus(
          permanentMeetingId.toString(),
          null,
          1700000000000L,
          user5Id.toString(),
          user1Id.toString(),
          null,
          null);

      verifyNoInteractions(eventDispatcher);
    }

    @Test
    @DisplayName("Meeting not found dispatches nothing")
    void relayUplinkStatus_meetingNotFound_noDispatch() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      participantService.relayUplinkStatus(
          permanentMeetingId.toString(),
          java.math.BigDecimal.valueOf(7.5),
          1700000000000L,
          null,
          user1Id.toString(),
          null,
          null);

      verifyNoInteractions(eventDispatcher);
    }

    @Test
    @DisplayName("Sender not a participant dispatches nothing")
    void relayUplinkStatus_senderNotParticipant_noDispatch() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.relayUplinkStatus(
          permanentMeetingId.toString(),
          java.math.BigDecimal.valueOf(7.5),
          1700000000000L,
          null,
          user5Id.toString(),
          null,
          null);

      verifyNoInteractions(eventDispatcher);
    }

    @Test
    @DisplayName("maxUplinkTier present is relayed on the outbound event")
    void relayUplinkStatus_maxUplinkTier_relayed() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.relayUplinkStatus(
          permanentMeetingId.toString(),
          java.math.BigDecimal.valueOf(7.5),
          1700000000000L,
          null,
          user1Id.toString(),
          1,
          null);

      ArgumentCaptor<DomainEvent> eventCaptor = ArgumentCaptor.forClass(DomainEvent.class);
      verify(eventDispatcher, times(1)).sendToUserExchange(anyList(), eventCaptor.capture());
      MeetingParticipantUplinkStatusChanged relayed =
          (MeetingParticipantUplinkStatusChanged) eventCaptor.getValue();
      assertEquals(1, relayed.getMaxUplinkTier());
    }

    @Test
    @DisplayName("null maxUplinkTier is relayed as null on the outbound event")
    void relayUplinkStatus_nullMaxUplinkTier_relayed() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.relayUplinkStatus(
          permanentMeetingId.toString(),
          java.math.BigDecimal.valueOf(7.5),
          1700000000000L,
          null,
          user1Id.toString(),
          null,
          null);

      ArgumentCaptor<DomainEvent> eventCaptor = ArgumentCaptor.forClass(DomainEvent.class);
      verify(eventDispatcher, times(1)).sendToUserExchange(anyList(), eventCaptor.capture());
      MeetingParticipantUplinkStatusChanged relayed =
          (MeetingParticipantUplinkStatusChanged) eventCaptor.getValue();
      assertNull(relayed.getMaxUplinkTier());
    }

    @Test
    @DisplayName("networkScore present is relayed on the outbound event")
    void relayUplinkStatus_networkScore_relayed() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.relayUplinkStatus(
          permanentMeetingId.toString(),
          java.math.BigDecimal.valueOf(6.4),
          1700000000000L,
          null,
          user1Id.toString(),
          null,
          null);

      ArgumentCaptor<DomainEvent> eventCaptor = ArgumentCaptor.forClass(DomainEvent.class);
      verify(eventDispatcher, times(1)).sendToUserExchange(anyList(), eventCaptor.capture());
      MeetingParticipantUplinkStatusChanged relayed =
          (MeetingParticipantUplinkStatusChanged) eventCaptor.getValue();
      assertEquals(java.math.BigDecimal.valueOf(6.4), relayed.getNetworkScore());
    }

    @Test
    @DisplayName("null networkScore (LOST) is relayed as null on the outbound event")
    void relayUplinkStatus_nullNetworkScore_relayed() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.relayUplinkStatus(
          permanentMeetingId.toString(),
          null,
          1700000000000L,
          null,
          user1Id.toString(),
          null,
          null);

      ArgumentCaptor<DomainEvent> eventCaptor = ArgumentCaptor.forClass(DomainEvent.class);
      verify(eventDispatcher, times(1)).sendToUserExchange(anyList(), eventCaptor.capture());
      MeetingParticipantUplinkStatusChanged relayed =
          (MeetingParticipantUplinkStatusChanged) eventCaptor.getValue();
      assertNull(relayed.getNetworkScore());
    }

    @Test
    @DisplayName("maxHardwareTier present is relayed on the outbound event")
    void relayUplinkStatus_maxHardwareTier_relayed() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.relayUplinkStatus(
          permanentMeetingId.toString(),
          java.math.BigDecimal.valueOf(7.5),
          1700000000000L,
          null,
          user1Id.toString(),
          2,
          2);

      ArgumentCaptor<DomainEvent> eventCaptor = ArgumentCaptor.forClass(DomainEvent.class);
      verify(eventDispatcher, times(1)).sendToUserExchange(anyList(), eventCaptor.capture());
      MeetingParticipantUplinkStatusChanged relayed =
          (MeetingParticipantUplinkStatusChanged) eventCaptor.getValue();
      assertEquals(2, relayed.getMaxHardwareTier());
    }

    @Test
    @DisplayName("null maxHardwareTier is relayed as null on the outbound event")
    void relayUplinkStatus_nullMaxHardwareTier_relayed() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.relayUplinkStatus(
          permanentMeetingId.toString(),
          java.math.BigDecimal.valueOf(7.5),
          1700000000000L,
          null,
          user1Id.toString(),
          null,
          null);

      ArgumentCaptor<DomainEvent> eventCaptor = ArgumentCaptor.forClass(DomainEvent.class);
      verify(eventDispatcher, times(1)).sendToUserExchange(anyList(), eventCaptor.capture());
      MeetingParticipantUplinkStatusChanged relayed =
          (MeetingParticipantUplinkStatusChanged) eventCaptor.getValue();
      assertNull(relayed.getMaxHardwareTier());
    }
  }
}
