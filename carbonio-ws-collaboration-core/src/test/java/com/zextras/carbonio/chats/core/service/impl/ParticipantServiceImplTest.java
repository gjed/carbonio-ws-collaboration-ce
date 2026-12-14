// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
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
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.data.entity.*;
import com.zextras.carbonio.chats.core.data.model.StaleParticipant;
import com.zextras.carbonio.chats.core.data.type.JoinStatus;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.exception.BadRequestException;
import com.zextras.carbonio.chats.core.exception.ChatsHttpException;
import com.zextras.carbonio.chats.core.exception.ConflictException;
import com.zextras.carbonio.chats.core.exception.ForbiddenException;
import com.zextras.carbonio.chats.core.exception.NotFoundException;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.infrastructure.event.EventDispatcher;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConnection;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerService;
import com.zextras.carbonio.chats.core.repository.ParticipantRepository;
import com.zextras.carbonio.chats.core.service.*;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.AudioStreamSettingsDto;
import com.zextras.carbonio.chats.model.HandStatusDto;
import com.zextras.carbonio.chats.model.JoinSettingsDto;
import com.zextras.carbonio.chats.model.MediaStreamSettingsDto;
import com.zextras.carbonio.chats.model.MediaStreamSettingsDto.TypeEnum;
import com.zextras.carbonio.chats.model.RoomTypeDto;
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

@UnitTest
class ParticipantServiceImplTest {

  private final ParticipantService participantService;
  private final MeetingService meetingService;
  private final RoomService roomService;
  private final MembersService membersService;
  private final ParticipantRepository participantRepository;
  private final VideoServerService videoServerService;
  private final EventDispatcher eventDispatcher;
  private final Clock clock;

  public ParticipantServiceImplTest() {
    this.meetingService = mock(MeetingService.class);
    this.roomService = mock(RoomService.class);
    this.membersService = mock(MembersService.class);
    this.participantRepository = mock(ParticipantRepository.class);
    this.videoServerService = mock(VideoServerService.class);
    this.eventDispatcher = mock(EventDispatcher.class);
    this.clock = mock(Clock.class);
    this.participantService =
        new ParticipantServiceImpl(
            meetingService,
            roomService,
            membersService,
            participantRepository,
            videoServerService,
            eventDispatcher,
            clock);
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
        .type(RoomTypeDto.GROUP)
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
        .type(RoomTypeDto.TEMPORARY)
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
            .active(true)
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
            .active(true)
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
      when(roomService.getRoom(roomId)).thenReturn(Optional.of(room));

      participantService.insertMeetingParticipant(
          permanentMeetingId,
          JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false),
          currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomService, times(1)).getRoom(roomId);
      verify(participantRepository, times(1))
          .getById(permanentMeetingId.toString(), user3Id.toString());
      verify(participantRepository, times(1))
          .insert(
              Participant.create(permanentMeeting, user3Id.toString())
                  .queueId(user3Queue1.toString())
                  .createdAt(OffsetDateTime.now(clock)));
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingParticipantJoined.create().meetingId(permanentMeetingId).userId(user3Id));
      verifyNoMoreInteractions(
          meetingService, roomService, participantRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName(
        "It replaces the previous session if the user was already inside the meeting, leaving"
            + " the videoserver connection to be replaced by the new one")
    void insertMeetingParticipant_testOkRemovePreviousSessionBeforeJoining() {
      UUID newQueue = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user2Id).queueId(newQueue);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomService.getRoom(roomId)).thenReturn(Optional.of(room));

      participantService.insertMeetingParticipant(
          permanentMeetingId,
          JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false),
          currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);

      verify(roomService, times(1)).getRoom(roomId);
      verifyNoInteractions(videoServerService);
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
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingParticipantJoined.create().meetingId(permanentMeetingId).userId(user2Id));
      verifyNoMoreInteractions(
          meetingService, roomService, participantRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If the meeting is not started, it throws a 'failed dependency' exception")
    void insertMeetingParticipant_testMeetingNotStarted() {
      UserPrincipal currentUser = UserPrincipal.create(user3Id).queueId(user3Queue1);
      permanentMeeting.active(false);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomService.getRoom(roomId)).thenReturn(Optional.of(room));

      ChatsHttpException exception =
          assertThrows(
              VideoServerException.class,
              () ->
                  participantService.insertMeetingParticipant(
                      permanentMeetingId, JoinSettingsDto.create(), currentUser));

      assertEquals(424, exception.getHttpStatusCode());
      verify(participantRepository, never()).insert(any());
      verifyNoInteractions(eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName(
        "If the current user is already a meeting participant, it throws a 'conflict' exception")
    void insertMeetingParticipant_testIsAlreadyMeetingParticipant() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomService.getRoom(roomId)).thenReturn(Optional.of(room));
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
      verify(roomService, times(1)).getRoom(roomId);
      verifyNoMoreInteractions(roomService, meetingService);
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
      when(roomService.getRoom(roomId)).thenReturn(Optional.of(room));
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
      verify(roomService, times(1)).getRoom(roomId);
      verifyNoMoreInteractions(roomService, meetingService);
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
      when(roomService.getRoom(scheduledRoomId)).thenReturn(Optional.of(scheduledRoom));

      JoinStatus meetingJoinStatus =
          participantService.insertMeetingParticipant(
              scheduledMeetingId,
              JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false),
              currentUser);

      assertEquals(JoinStatus.ACCEPTED, meetingJoinStatus);
      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);
      verify(roomService, times(1)).getRoom(scheduledRoomId);
      verify(participantRepository, times(1))
          .getById(scheduledMeetingId.toString(), user1Id.toString());
      verify(participantRepository, times(1))
          .insert(
              Participant.create(scheduledMeeting, user1Id.toString())
                  .queueId(user1Queue1.toString())
                  .createdAt(OffsetDateTime.now(clock)));
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString()),
              MeetingParticipantJoined.create().meetingId(scheduledMeetingId).userId(user1Id));
      verifyNoMoreInteractions(
          meetingService, roomService, participantRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName(
        "It replaces the previous session if the user was already inside the meeting, leaving"
            + " the videoserver connection to be replaced by the new one")
    void insertMeetingParticipant_testOkRemovePreviousSessionBeforeJoining() {
      UUID newQueue = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(newQueue);
      scheduledMeeting.participants(List.of(participant1Session1));
      when(meetingService.getMeetingEntity(scheduledMeetingId))
          .thenReturn(Optional.of(scheduledMeeting));
      when(roomService.getRoom(scheduledRoomId)).thenReturn(Optional.of(scheduledRoom));

      JoinStatus meetingJoinStatus =
          participantService.insertMeetingParticipant(
              scheduledMeetingId,
              JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false),
              currentUser);

      assertEquals(JoinStatus.ACCEPTED, meetingJoinStatus);
      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);

      verify(roomService, times(1)).getRoom(scheduledRoomId);
      verifyNoInteractions(videoServerService);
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
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString()),
              MeetingParticipantJoined.create().meetingId(scheduledMeetingId).userId(user1Id));
      verifyNoMoreInteractions(
          meetingService, roomService, participantRepository, videoServerService, eventDispatcher);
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
      when(roomService.getRoom(roomId)).thenReturn(Optional.of(room));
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
      when(roomService.getRoomAndValidateUser(roomId, currentUser, false)).thenReturn(room);
      when(participantRepository.getByMeetingId(permanentMeetingId.toString()))
          .thenReturn(List.of(participant2Session1));

      participantService.removeMeetingParticipant(permanentMeetingId, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomService, times(1)).getRoomAndValidateUser(roomId, currentUser, false);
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
          roomService,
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
      when(roomService.getRoomAndValidateUser(roomId, currentUser, false)).thenReturn(room);
      when(participantRepository.getByMeetingId(meeting2Id.toString())).thenReturn(List.of());

      participantService.removeMeetingParticipant(meeting2Id, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(meeting2Id);
      verify(roomService, times(1)).getRoomAndValidateUser(roomId, currentUser, false);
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
          roomService,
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
      when(roomService.getRoomAndValidateUser(scheduledRoomId, currentUser, false))
          .thenReturn(scheduledRoom);
      when(participantRepository.getByMeetingId(scheduledMeetingId.toString()))
          .thenReturn(List.of(participant4Session1));

      participantService.removeMeetingParticipant(scheduledMeetingId, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);
      verify(roomService, times(1)).getRoomAndValidateUser(scheduledRoomId, currentUser, false);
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
          roomService,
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
      when(roomService.getRoomAndValidateUser(scheduledRoomId, currentUser, false))
          .thenReturn(scheduledRoom);
      when(participantRepository.getByMeetingId(scheduledMeetingId.toString()))
          .thenReturn(List.of(participant1Session1));

      participantService.removeMeetingParticipant(scheduledMeetingId, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);
      verify(roomService, times(1)).getRoomAndValidateUser(scheduledRoomId, currentUser, false);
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
          roomService,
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
      when(roomService.getRoomAndValidateUser(scheduledRoomId, currentUser, false))
          .thenReturn(scheduledRoom);
      when(participantRepository.getByMeetingId(scheduledMeetingId.toString()))
          .thenReturn(List.of(participant1Session1));

      participantService.removeMeetingParticipant(scheduledMeetingId, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);
      verify(roomService, times(1)).getRoomAndValidateUser(scheduledRoomId, currentUser, false);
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
          roomService,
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
      verify(roomService, times(1)).getRoomAndValidateUser(roomId, currentUser, false);
      verifyNoMoreInteractions(meetingService, roomService, membersService);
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
      when(roomService.getRoomAndValidateUser(roomId, currentUser, true)).thenReturn(room);
      when(participantRepository.getByMeetingId(permanentMeetingId.toString()))
          .thenReturn(List.of(participant1Session1, participant2Session1));

      participantService.kickMeetingParticipant(permanentMeetingId, user4Id, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(roomService, times(1)).getRoomAndValidateUser(roomId, currentUser, true);
      InOrder kick = inOrder(participantRepository, eventDispatcher, videoServerService);
      kick.verify(participantRepository, times(1)).remove(participant4Session1);
      kick.verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(permanentMeetingId)
                  .userId(user4Id)
                  .reason(MeetingParticipantLeftReason.KICKED));
      kick.verify(videoServerService, times(1))
          .kickMeetingParticipant(user4Id.toString(), permanentMeetingId.toString());
      verify(participantRepository, times(1)).getByMeetingId(permanentMeetingId.toString());
      verifyNoMoreInteractions(
          meetingService,
          roomService,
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
      when(roomService.getRoomAndValidateUser(roomId, currentUser, true)).thenReturn(room);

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
      when(roomService.getRoomAndValidateUser(scheduledRoomId, currentUser, true))
          .thenReturn(scheduledRoom);
      when(participantRepository.getByMeetingId(scheduledMeetingId.toString()))
          .thenReturn(List.of(participant1Session1));

      participantService.kickMeetingParticipant(scheduledMeetingId, user4Id, currentUser);

      verify(meetingService, times(1)).getMeetingEntity(scheduledMeetingId);
      verify(roomService, times(1)).getRoomAndValidateUser(scheduledRoomId, currentUser, true);
      InOrder kick = inOrder(participantRepository, eventDispatcher, videoServerService);
      kick.verify(participantRepository, times(1)).remove(participant4Session1);
      kick.verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user4Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(scheduledMeetingId)
                  .userId(user4Id)
                  .reason(MeetingParticipantLeftReason.KICKED));
      kick.verify(videoServerService, times(1))
          .kickMeetingParticipant(user4Id.toString(), scheduledMeetingId.toString());
      verify(participantRepository, times(1)).getByMeetingId(scheduledMeetingId.toString());
      verify(membersService, times(1)).deleteRoomMember(user4Id.toString(), scheduledRoom);
      verifyNoMoreInteractions(
          meetingService,
          roomService,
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
      when(roomService.getRoomAndValidateUser(roomId, currentUser, true))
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
      verify(roomService, times(1)).getRoomAndValidateUser(roomId, currentUser, true);
      verifyNoMoreInteractions(meetingService, roomService);
      verifyNoInteractions(
          membersService, participantRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If the moderator tries to kick itself, it throws a 'bad request' exception")
    void kickMeetingParticipant_testErrorKickItself() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomService.getRoomAndValidateUser(roomId, currentUser, true)).thenReturn(room);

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
      when(roomService.getRoomAndValidateUser(roomId, currentUser, true)).thenReturn(room);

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
    @DisplayName(
        "If the videoserver removal cannot be scheduled, the kick still completes: the user is"
            + " removed and notified, and the meeting is still checked for emptiness")
    void kickMeetingParticipant_testOkEvenIfTheRemovalCannotBeScheduled() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomService.getRoomAndValidateUser(roomId, currentUser, true)).thenReturn(room);
      doThrow(new VideoServerException("routing unavailable"))
          .when(videoServerService)
          .kickMeetingParticipant(user4Id.toString(), permanentMeetingId.toString());

      assertDoesNotThrow(
          () ->
              participantService.kickMeetingParticipant(permanentMeetingId, user4Id, currentUser));

      verify(participantRepository, times(1)).getByMeetingId(permanentMeetingId.toString());
      verify(participantRepository, times(1)).remove(participant4Session1);
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingParticipantLeft.create()
                  .meetingId(permanentMeetingId)
                  .userId(user4Id)
                  .reason(MeetingParticipantLeftReason.KICKED));
      verify(videoServerService, never()).destroyMeetingParticipant(any(), any());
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
          .type(RoomTypeDto.ONE_TO_ONE)
          .subscriptions(
              List.of(
                  Subscription.create(oneToOneRoom, user1Id.toString()).owner(true),
                  Subscription.create(oneToOneRoom, user4Id.toString()).owner(true)));
      when(roomService.getRoomAndValidateUser(roomId, currentUser, true)).thenReturn(oneToOneRoom);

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
          roomService, membersService, participantRepository, videoServerService, eventDispatcher);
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
          MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true),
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
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingMediaStreamChanged.create()
                  .meetingId(permanentMeetingId)
                  .userId(user1Id)
                  .mediaType(MediaType.VIDEO)
                  .active(true));

      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomService);
    }

    @Test
    @DisplayName("If video stream is already enabled for the current user, correctly it ignores")
    void enableVideoStream_testOkVideoStreamAlreadyEnabledWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateMediaStream(
          permanentMeetingId,
          MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true),
          UserPrincipal.create(user4Id).queueId(user4Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
                      MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true),
                      UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(roomService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verify(roomService, times(1)).getRoomAndValidateUser(roomId, currentUser, true);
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
          .muteAudioStream(user4Id.toString(), permanentMeetingId.toString());
      verifyNoMoreInteractions(
          meetingService, roomService, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName(
        "If the videoserver cannot mute another user, neither the flag nor the event is applied and"
            + " the error is returned")
    void disableAudioStream_testErrorVideoServerMuteFails() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).queueId(user1Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      doThrow(new VideoServerException("rejected"))
          .when(videoServerService)
          .muteAudioStream(user4Id.toString(), permanentMeetingId.toString());

      assertThrows(
          VideoServerException.class,
          () ->
              participantService.updateAudioStream(
                  permanentMeetingId,
                  AudioStreamSettingsDto.create().userToModerate(user4Id.toString()).enabled(false),
                  currentUser));

      verifyNoInteractions(participantRepository, eventDispatcher);
    }

    @Test
    @DisplayName(
        "If audio stream is already disabled for another user, it still mutes the microphone only")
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
      verify(roomService, times(1)).getRoomAndValidateUser(roomId, currentUser, true);
      verify(videoServerService, times(1))
          .muteAudioStream(user2Id.toString(), permanentMeetingId.toString());
      verifyNoMoreInteractions(meetingService, roomService, videoServerService);
      verifyNoInteractions(participantRepository, eventDispatcher);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName(
        "If the user who performed the action isn't a moderator, it throws a 'forbidden' exception")
    void disableAudioStream_testErrorUserIsNotAModerator() {
      UserPrincipal user = UserPrincipal.create(user2Id).queueId(user2Queue1);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(roomService.getRoomAndValidateUser(roomId, user, true))
          .thenThrow(
              new ForbiddenException(
                  String.format("User '%s' is not an owner of room '%s'", user.getId(), roomId)));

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
      verify(roomService, times(1)).getRoomAndValidateUser(roomId, user, true);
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
          MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(true),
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
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user4Id.toString()),
              MeetingMediaStreamChanged.create()
                  .meetingId(permanentMeetingId)
                  .userId(user1Id)
                  .mediaType(MediaType.SCREEN)
                  .active(true));

      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoInteractions(roomService);
    }

    @Test
    @DisplayName("If screen stream is already enabled for the current user, correctly it ignores")
    void enableScreenStream_testOkScreenStreamAlreadyEnabledWithSessionEqualToCurrent() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      participantService.updateMediaStream(
          permanentMeetingId,
          MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(true),
          UserPrincipal.create(user4Id).queueId(user4Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
                          ,
                      UserPrincipal.create(user3Id).queueId(user3Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Not Found - User '%s' not found into meeting '%s'", user3Id, permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
                          ,
                      UserPrincipal.create(user3Id).queueId(user3Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting '%s' not found", permanentMeetingId),
          exception.getMessage());

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verifyNoMoreInteractions(meetingService);
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(roomService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      when(participantRepository.getHandRaisedByMeetingId(permanentMeetingId.toString()))
          .thenReturn(
              List.of(
                  Participant.create(permanentMeeting, user1Id.toString()).handRaisedAt(dateTime)));

      participantService.updateHandStatus(
          permanentMeetingId,
          HandStatusDto.create().raised(true),
          UserPrincipal.create(user1Id).queueId(user1Queue1));

      verify(meetingService, times(1)).getMeetingEntity(permanentMeetingId);
      verify(participantRepository, times(1)).update(participant1Session1.handRaisedAt(dateTime));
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
      verifyNoInteractions(roomService);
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
      verifyNoInteractions(roomService);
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
      verify(participantRepository, times(1)).update(participant2Session1.handRaisedAt(dateTime));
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
      verifyNoInteractions(roomService);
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
      verify(participantRepository, times(1)).update(participant1Session1.handRaisedAt(null));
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
      verifyNoInteractions(roomService);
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
      verify(participantRepository, times(1)).update(participant4Session1.handRaisedAt(null));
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
      verifyNoInteractions(roomService);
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
      verifyNoInteractions(roomService);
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
      verify(roomService, times(1)).getRoomAndValidateUser(roomId, currentUser, true);
      verify(participantRepository, times(1)).update(participant4Session1.handRaisedAt(null));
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
      verifyNoMoreInteractions(roomService);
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
      verifyNoMoreInteractions(roomService);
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
      when(roomService.getRoomAndValidateUser(roomId, currentUser, true))
          .thenThrow(
              new ForbiddenException(
                  String.format(
                      "User '%s' is not an owner of room '%s'", currentUser.getId(), roomId)));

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
      verify(roomService, times(1)).getRoomAndValidateUser(roomId, currentUser, true);

      verifyNoMoreInteractions(
          meetingService, participantRepository, eventDispatcher, videoServerService);
      verifyNoMoreInteractions(roomService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(roomService, participantRepository, eventDispatcher, videoServerService);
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
      verifyNoInteractions(meetingService, roomService, eventDispatcher, videoServerService);
    }

    @Test
    @DisplayName("Get meeting participants by queueId with not existing session")
    void getByQueueId_testErrorNotExistingSession() {
      when(participantRepository.getByQueueId(user3Queue1.toString())).thenReturn(Optional.empty());

      Optional<Participant> participantOpt = participantService.getByQueueId(user3Queue1);

      assertFalse(participantOpt.isPresent());

      verify(participantRepository, times(1)).getByQueueId(user3Queue1.toString());
      verifyNoMoreInteractions(participantRepository);
      verifyNoInteractions(meetingService, roomService, eventDispatcher, videoServerService);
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
      verifyNoInteractions(meetingService, roomService, eventDispatcher, videoServerService);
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
      verifyNoInteractions(meetingService, roomService, eventDispatcher, videoServerService);
    }
  }

  @Nested
  @DisplayName("Get media connection tests")
  class GetMediaConnectionTests {

    @Test
    @DisplayName("A participant of an active meeting gets its videoserver connection")
    void getMediaConnection_testOk() {
      UserPrincipal currentUser = UserPrincipal.create(user2Id).queueId(user2Queue1);
      VideoServerConnection connection =
          new VideoServerConnection("/services/videoserver", "fixture-token");
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(videoServerService.getConnection(user2Id.toString(), permanentMeetingId.toString()))
          .thenReturn(connection);

      assertEquals(
          connection, participantService.getMediaConnection(permanentMeetingId, currentUser));
      verifyNoInteractions(participantRepository, eventDispatcher, roomService);
    }

    @Test
    @DisplayName("If the meeting doesn't exist, it throws a 'not found' exception")
    void getMediaConnection_testErrorMeetingNotExists() {
      when(meetingService.getMeetingEntity(permanentMeetingId)).thenReturn(Optional.empty());

      assertThrows(
          NotFoundException.class,
          () ->
              participantService.getMediaConnection(
                  permanentMeetingId, UserPrincipal.create(user1Id).queueId(user1Queue1)));
      verifyNoInteractions(videoServerService);
    }

    @Test
    @DisplayName("If the user isn't a meeting participant, it throws a 'not found' exception")
    void getMediaConnection_testErrorUserIsNotMeetingParticipant() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () ->
                  participantService.getMediaConnection(
                      permanentMeetingId, UserPrincipal.create(user3Id).queueId(user3Queue1)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      verifyNoInteractions(videoServerService);
    }

    @Test
    @DisplayName("If the meeting isn't active, it throws a 'bad request' exception")
    void getMediaConnection_testErrorMeetingNotActive() {
      permanentMeeting.active(false);
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));

      ChatsHttpException exception =
          assertThrows(
              BadRequestException.class,
              () ->
                  participantService.getMediaConnection(
                      permanentMeetingId, UserPrincipal.create(user1Id).queueId(user1Queue1)));

      assertEquals(Status.BAD_REQUEST.getStatusCode(), exception.getHttpStatusCode());
      verifyNoInteractions(videoServerService);
    }

    @Test
    @DisplayName("If the videoserver cannot open the room, it throws a 'failed dependency' exception")
    void getMediaConnection_testErrorVideoServer() {
      when(meetingService.getMeetingEntity(permanentMeetingId))
          .thenReturn(Optional.of(permanentMeeting));
      when(videoServerService.getConnection(user1Id.toString(), permanentMeetingId.toString()))
          .thenThrow(new VideoServerException("down"));

      assertThrows(
          VideoServerException.class,
          () ->
              participantService.getMediaConnection(
                  permanentMeetingId, UserPrincipal.create(user1Id).queueId(user1Queue1)));
    }
  }
}
