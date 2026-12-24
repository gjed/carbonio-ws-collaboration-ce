// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.zextras.carbonio.async.model.*;
import com.zextras.carbonio.async.model.MeetingDeleted;
import com.zextras.carbonio.async.model.MeetingStarted;
import com.zextras.carbonio.async.model.MeetingStopped;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.data.entity.MeetingBuilder;
import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.data.entity.ParticipantBuilder;
import com.zextras.carbonio.chats.core.data.entity.Room;
import com.zextras.carbonio.chats.core.data.entity.Subscription;
import com.zextras.carbonio.chats.core.data.entity.SystemEvent;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.data.type.RoomType;
import com.zextras.carbonio.chats.core.exception.ChatsHttpException;
import com.zextras.carbonio.chats.core.exception.ConflictException;
import com.zextras.carbonio.chats.core.exception.ForbiddenException;
import com.zextras.carbonio.chats.core.exception.NotFoundException;
import com.zextras.carbonio.chats.core.infrastructure.event.EventDispatcher;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerService;
import com.zextras.carbonio.chats.core.infrastructure.websocket.EventWebSocketSessions;
import com.zextras.carbonio.chats.core.metrics.ChatsMetrics;
import com.zextras.carbonio.chats.core.repository.MeetingRepository;
import com.zextras.carbonio.chats.core.repository.ParticipantRepository;
import com.zextras.carbonio.chats.core.repository.RoomRepository;
import com.zextras.carbonio.chats.core.service.ChatMessageService;
import com.zextras.carbonio.chats.core.service.MeetingService;
import com.zextras.carbonio.chats.core.service.MembersService;
import com.zextras.carbonio.chats.core.service.RoomAccess;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.MeetingTypeDto;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.ws.rs.core.Response.Status;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;

@UnitTest
class MeetingServiceImplTest {

  private final MeetingService meetingService;
  private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
  private final ChatsMetrics chatsMetrics =
      new ChatsMetrics(meterRegistry, mock(EventWebSocketSessions.class));
  private final MeetingRepository meetingRepository;
  private final RoomAccess roomAccess;
  private final RoomRepository roomRepository;
  private final MembersService membersService;
  private final ParticipantRepository participantRepository;
  private final VideoServerService videoServerService;
  private final EventDispatcher eventDispatcher;
  private final ChatMessageService chatMessageService;
  private final Clock clock;

  public MeetingServiceImplTest() {
    this.meetingRepository = mock(MeetingRepository.class);
    this.roomAccess = mock(RoomAccess.class);
    this.roomRepository = mock(RoomRepository.class);
    this.membersService = mock(MembersService.class);
    this.participantRepository = mock(ParticipantRepository.class);
    this.videoServerService = mock(VideoServerService.class);
    this.eventDispatcher = mock(EventDispatcher.class);
    this.clock = mock(Clock.class);
    this.chatMessageService = mock(ChatMessageService.class);
    ObjectMapper objectMapper = JsonMapper.builder().addModule(new JavaTimeModule()).build();
    this.meetingService =
        new MeetingServiceImpl(
            meetingRepository,
            roomAccess,
            roomRepository,
            membersService,
            participantRepository,
            videoServerService,
            eventDispatcher,
            chatMessageService,
            objectMapper,
            clock,
            chatsMetrics);
  }

  private double meetingsStarted(String type) {
    return meterRegistry.get("carbonio.wsc.meetings.started").tag("type", type).counter().count();
  }

  private UUID user1Id;
  private UUID session1User1Id;
  private UUID user2Id;
  private UUID session1User2Id;
  private UUID user3Id;
  private UUID session1User3Id;

  private UUID room1Id;
  private UUID room2Id;
  private UUID room3Id;
  private Room room1;
  private Room room2;
  private UUID meeting1Id;
  private UUID meeting2Id;
  private Meeting meeting1;
  private Meeting meeting2;

  @BeforeEach
  void init() {
    when(clock.instant()).thenReturn(Instant.parse("2022-01-01T11:00:00Z"));
    when(clock.getZone()).thenReturn(ZoneId.of("UTC+01:00"));

    user1Id = UUID.randomUUID();
    session1User1Id = UUID.randomUUID();
    user2Id = UUID.randomUUID();
    session1User2Id = UUID.randomUUID();
    user3Id = UUID.randomUUID();
    session1User3Id = UUID.randomUUID();

    room1Id = UUID.randomUUID();
    room1 = Room.create();
    room1
        .id(room1Id.toString())
        .type(RoomType.GROUP)
        .name("room1")
        .description("Room one")
        .subscriptions(
            List.of(
                Subscription.create(room1, user1Id.toString()).owner(true),
                Subscription.create(room1, user2Id.toString()).owner(false),
                Subscription.create(room1, user3Id.toString()).owner(false)));
    room2Id = UUID.randomUUID();
    room3Id = UUID.randomUUID();

    meeting1Id = UUID.randomUUID();
    meeting1 = Meeting.create();
    meeting1
        .id(meeting1Id.toString())
        .roomId(room1Id.toString())
        .name("test")
        .meetingType(MeetingType.PERMANENT)
        .participants(
            List.of(
                ParticipantBuilder.create(meeting1, user1Id.toString())
                    .queueId(session1User1Id)
                    .audioStreamOn(true)
                    .videoStreamOn(true)
                    .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                    .build(),
                ParticipantBuilder.create(meeting1, user2Id.toString())
                    .queueId(session1User2Id)
                    .audioStreamOn(false)
                    .videoStreamOn(true)
                    .createdAt(OffsetDateTime.parse("2022-01-01T13:30:00Z"))
                    .build(),
                ParticipantBuilder.create(meeting1, user3Id.toString())
                    .queueId(session1User3Id)
                    .createdAt(OffsetDateTime.parse("2022-01-01T13:15:00Z"))
                    .build()));
    room2 = Room.create();
    room2.id(room2Id.toString()).meetingId(meeting1Id.toString());
    meeting2Id = UUID.randomUUID();
    meeting2 = Meeting.create();
    meeting2
        .id(meeting2Id.toString())
        .roomId(room2Id.toString())
        .meetingType(MeetingType.SCHEDULED)
        .participants(
            List.of(
                ParticipantBuilder.create(meeting1, user1Id.toString())
                    .queueId(session1User1Id)
                    .audioStreamOn(true)
                    .videoStreamOn(true)
                    .createdAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                    .build(),
                ParticipantBuilder.create(meeting1, user3Id.toString())
                    .queueId(session1User3Id)
                    .createdAt(OffsetDateTime.parse("2022-01-01T13:15:00Z"))
                    .build()));
  }

  @AfterEach
  void cleanup() {
    reset(
        meetingRepository,
        roomAccess,
        roomRepository,
        participantRepository,
        membersService,
        videoServerService);
  }

  @Nested
  @DisplayName("Create Meeting tests")
  class CreateMeetingTests {

    @Test
    @DisplayName("Create meeting from room test")
    void createMeetingFromRoom_testOk() {
      UserPrincipal user = UserPrincipal.create(user1Id);
      String meetingName = "test";
      MeetingType meetingType = MeetingType.PERMANENT;
      OffsetDateTime createdAt = OffsetDateTime.parse("2022-01-01T10:00:00Z");
      UUID meetingId = UUID.randomUUID();
      Meeting meeting =
          MeetingBuilder.create(meetingId)
              .roomId(room1Id)
              .meetingType(meetingType)
              .createdAt(createdAt)
              .build()
              .name(meetingName)
              .active(false);
      when(roomAccess.loadForMember(room1Id, user)).thenReturn(room1);
      when(meetingRepository.insert(any(Meeting.class))).thenReturn(meeting);

      Meeting createdMeeting =
          meetingService.createMeeting(user, meetingName, MeetingTypeDto.PERMANENT, room1Id, null);
      assertEquals(meetingId.toString(), createdMeeting.getId());
      assertEquals(room1Id.toString(), createdMeeting.getRoomId());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              anyList(),
              eq(
                  MeetingCreated.create()
                      .meetingId(meetingId)
                      .roomId(room1Id)
                      .createdAt(createdAt)));
    }

    @Test
    @DisplayName("Fail to create meeting if already present")
    void createMeetingFromRoom_testKO() {
      UserPrincipal user = UserPrincipal.create(user1Id);
      String meetingName = "test";
      when(roomAccess.loadForMember(room2Id, user)).thenReturn(room2);

      assertThrows(
          ConflictException.class,
          () ->
              meetingService.createMeeting(
                  user, meetingName, MeetingTypeDto.PERMANENT, room2Id, null));
    }
  }

  @Nested
  @DisplayName("start meeting tests")
  class StartMeetingTests {

    @Test
    @DisplayName("Starts a meeting")
    void startMeeting_testOk() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .active(false);
      Meeting updatedMeeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .startedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
              .active(true);
      String xmppMessage = "xmpp-message";
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.markStarted(meeting)).thenReturn(Optional.of(updatedMeeting));
      when(roomAccess.loadForMember(roomId, currentUser))
          .thenReturn(
              Room.create()
                  .subscriptions(List.of(Subscription.create().userId(user1Id.toString()))));
      meetingService.startMeeting(currentUser, meetingId);
      verify(meetingRepository, times(1)).getById(meetingId.toString());
      verify(meetingRepository, times(1)).markStarted(meeting);
      verify(videoServerService, times(1)).startMeeting(meetingId.toString());
      verify(videoServerService, times(0)).stopMeeting(meetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString()),
              MeetingStarted.create()
                  .meetingId(meetingId)
                  .starterUser(user1Id)
                  .startedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z")));
      assertEquals(1.0, meetingsStarted("permanent"));
      assertEquals(0.0, meetingsStarted("scheduled"));
      verifyNoMoreInteractions(videoServerService, meetingRepository);
    }

    @Test
    @DisplayName("Starting a scheduled meeting is counted by type")
    void startMeeting_countsScheduled() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.SCHEDULED)
              .id(meetingId.toString())
              .active(false);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.markStarted(meeting))
          .thenReturn(
              Optional.of(
                  Meeting.create()
                      .roomId(roomId.toString())
                      .name("test")
                      .meetingType(MeetingType.SCHEDULED)
                      .id(meetingId.toString())
                      .startedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                      .active(true)));
      when(roomAccess.loadForMember(roomId, currentUser))
          .thenReturn(
              Room.create()
                  .subscriptions(List.of(Subscription.create().userId(user1Id.toString()))));

      meetingService.startMeeting(currentUser, meetingId);

      assertEquals(1.0, meetingsStarted("scheduled"));
      assertEquals(0.0, meetingsStarted("permanent"));
    }

    @Test
    @DisplayName("A start that lost the race to a concurrent start is not counted nor notified")
    void startMeeting_alreadyActivatedByConcurrentStart() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .active(false);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.markStarted(meeting)).thenReturn(Optional.empty());
      when(roomAccess.loadForMember(roomId, currentUser))
          .thenReturn(
              Room.create()
                  .subscriptions(List.of(Subscription.create().userId(user1Id.toString()))));

      Meeting result = meetingService.startMeeting(currentUser, meetingId);

      assertSame(meeting, result);
      assertEquals(0.0, meetingsStarted("permanent"));
      verifyNoInteractions(eventDispatcher);
    }

    @Test
    @DisplayName("Starts a one-to-one meeting")
    void startOneToOneMeeting_testOk() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).name("bob");
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .active(false);
      Meeting updatedMeeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .startedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
              .active(true);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.markStarted(meeting)).thenReturn(Optional.of(updatedMeeting));
      when(roomAccess.loadForMember(roomId, currentUser))
          .thenReturn(
              Room.create()
                  .id(roomId.toString())
                  .type(RoomType.ONE_TO_ONE)
                  .meetingId(meetingId.toString())
                  .subscriptions(
                      List.of(
                          Subscription.create().userId(user1Id.toString()),
                          Subscription.create().userId(user2Id.toString()))));
      meetingService.startMeeting(currentUser, meetingId);
      verify(meetingRepository, times(1)).getById(meetingId.toString());
      verify(meetingRepository, times(1)).markStarted(meeting);
      verify(videoServerService, times(1)).startMeeting(meetingId.toString());
      verify(videoServerService, times(0)).stopMeeting(meetingId.toString());
      org.mockito.ArgumentCaptor<SystemEvent> inserted =
          org.mockito.ArgumentCaptor.forClass(SystemEvent.class);
      verify(chatMessageService).insertSystemEvent(inserted.capture());
      assertEquals(user1Id.toString(), inserted.getValue().getActorId());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString()),
              MeetingStarted.create()
                  .meetingId(meetingId)
                  .starterUser(user1Id)
                  .startedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
                  .systemEventId(inserted.getValue().getId()));
      verifyNoMoreInteractions(videoServerService, meetingRepository);
    }

    @Test
    @DisplayName("Starts a meeting that is already active")
    void startMeeting_testOkAlreadyActive() {
      UserPrincipal currentUser = UserPrincipal.create(user2Id).name("alice");
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      OffsetDateTime startedAt = OffsetDateTime.parse("2022-01-01T12:00:00Z");
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .startedAt(startedAt)
              .active(true);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(roomAccess.loadForMember(roomId, currentUser))
          .thenReturn(
              Room.create()
                  .id(roomId.toString())
                  .type(RoomType.ONE_TO_ONE)
                  .meetingId(meetingId.toString())
                  .subscriptions(
                      List.of(
                          Subscription.create().userId(user1Id.toString()),
                          Subscription.create().userId(user2Id.toString()))));

      Meeting meetingDto = meetingService.startMeeting(currentUser, meetingId);

      assertEquals(meetingId.toString(), meetingDto.getId());
      assertEquals(startedAt, meetingDto.getStartedAt());
      verify(meetingRepository, times(1)).getById(meetingId.toString());
      verify(roomAccess, times(1)).loadForMember(roomId, currentUser);
      assertEquals(0.0, meetingsStarted("permanent"));
      verifyNoMoreInteractions(meetingRepository, roomAccess, roomRepository);
      verifyNoInteractions(
          videoServerService, participantRepository, eventDispatcher, chatMessageService);
    }

    @Test
    @DisplayName("Starts a meeting that is already active without running the after-start hook")
    void startMeeting_testAlreadyActiveSkipsAfterMeetingStartedHook() {
      MeetingServiceImpl spiedMeetingService = spy((MeetingServiceImpl) meetingService);
      UserPrincipal currentUser = UserPrincipal.create(user2Id).name("alice");
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .startedAt(OffsetDateTime.parse("2022-01-01T12:00:00Z"))
              .active(true);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(roomAccess.loadForMember(roomId, currentUser))
          .thenReturn(
              Room.create()
                  .id(roomId.toString())
                  .type(RoomType.ONE_TO_ONE)
                  .meetingId(meetingId.toString())
                  .subscriptions(
                      List.of(
                          Subscription.create().userId(user1Id.toString()),
                          Subscription.create().userId(user2Id.toString()))));

      spiedMeetingService.startMeeting(currentUser, meetingId);

      verify(spiedMeetingService, never()).afterMeetingStarted(any(), any(), any());
    }

    @Test
    @DisplayName("Starts a meeting of a room the user is not a member of")
    void startMeeting_testErrorUserNotRoomMember() {
      UserPrincipal currentUser = UserPrincipal.create(user3Id);
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .active(false);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(roomAccess.loadForMember(roomId, currentUser)).thenThrow(new ForbiddenException());

      assertThrows(
          ForbiddenException.class, () -> meetingService.startMeeting(currentUser, meetingId));

      verify(meetingRepository, times(1)).getById(meetingId.toString());
      verifyNoMoreInteractions(meetingRepository);
      verifyNoInteractions(
          videoServerService, participantRepository, eventDispatcher, chatMessageService);
    }

    @Test
    @DisplayName("Starts a meeting that does not exist")
    void startMeeting_testErrorMeetingNotExists() {
      when(meetingRepository.getById(meeting1Id.toString())).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () -> meetingService.startMeeting(UserPrincipal.create(user1Id), meeting1Id));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting with id '%s' not found", meeting1Id),
          exception.getMessage());

      verify(meetingRepository, times(1)).getById(meeting1Id.toString());
      verifyNoMoreInteractions(meetingRepository);
      verifyNoInteractions(
          membersService, videoServerService, eventDispatcher, roomAccess, roomRepository);
    }
  }

  @Nested
  @DisplayName("Stop meeting tests")
  class StopMeetingTests {

    @Test
    @DisplayName("Stops a meeting")
    void stopMeeting_testOk() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .startedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
              .active(true);
      Meeting updatedMeeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .active(false);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      Room room =
          Room.create()
              .id(roomId.toString())
              .meetingId(meetingId.toString())
              .type(RoomType.GROUP)
              .subscriptions(
                  List.of(
                      Subscription.create().userId(user1Id.toString()).owner(true),
                      Subscription.create().userId(user2Id.toString())));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.ofNullable(room));
      meetingService.stopMeeting(currentUser, meetingId);
      verify(meetingRepository, times(1)).getById(meetingId.toString());
      verify(meetingRepository, times(1)).markStopped(meeting);
      verify(participantRepository, times(1)).clear(meetingId.toString());
      verify(videoServerService, times(0)).startMeeting(meetingId.toString());
      verify(videoServerService, times(1)).stopMeeting(meetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString()),
              MeetingStopped.create().meetingId(meetingId).endedBy(user1Id));
      verifyNoMoreInteractions(
          participantRepository, videoServerService, membersService, meetingRepository);
    }

    @Test
    @DisplayName("Stops a meeting on a temporary room")
    void stopMeetingOnTemporaryRoom_testOk() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.SCHEDULED)
              .id(meetingId.toString())
              .startedAt(OffsetDateTime.parse("2022-01-01T13:00:00Z"))
              .active(true);
      Meeting updatedMeeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.SCHEDULED)
              .id(meetingId.toString())
              .active(false);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      Room room =
          Room.create()
              .id(roomId.toString())
              .meetingId(meetingId.toString())
              .type(RoomType.TEMPORARY)
              .subscriptions(
                  List.of(
                      Subscription.create().userId(user1Id.toString()).owner(true),
                      Subscription.create().userId(user2Id.toString()),
                      Subscription.create().userId(user3Id.toString()).external(true)));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.ofNullable(room));
      meetingService.stopMeeting(currentUser, meetingId);
      verify(meetingRepository, times(1)).getById(meetingId.toString());
      verify(meetingRepository, times(1)).markStopped(meeting);
      verify(participantRepository, times(1)).clear(meetingId.toString());
      verify(videoServerService, times(0)).startMeeting(meetingId.toString());
      verify(videoServerService, times(1)).stopMeeting(meetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingStopped.create().meetingId(meetingId).endedBy(user1Id));
      verify(membersService, times(1)).deleteRoomMember(user2Id.toString(), room);
      verify(membersService, times(1)).deleteRoomMember(user3Id.toString(), room);
      verifyNoMoreInteractions(
          participantRepository, videoServerService, membersService, meetingRepository);
    }

    @Test
    @DisplayName("Stops a one-to-one meeting")
    void stopOneToOneMeeting_testOk() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      OffsetDateTime startedAt = OffsetDateTime.parse("2022-01-01T10:30:00Z");
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .startedAt(startedAt)
              .active(true);
      Meeting updatedMeeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .active(false);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      Room room =
          Room.create()
              .id(roomId.toString())
              .meetingId(meetingId.toString())
              .type(RoomType.ONE_TO_ONE)
              .subscriptions(
                  List.of(
                      Subscription.create().userId(user1Id.toString()),
                      Subscription.create().userId(user2Id.toString())));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.of(room));
      OffsetDateTime endedAt = startedAt.plusSeconds(1800);
      when(chatMessageService.insertSystemEvent(any(SystemEvent.class)))
          .thenAnswer(i -> i.<SystemEvent>getArgument(0).createdAt(endedAt));

      meetingService.stopMeeting(currentUser, meetingId);

      verify(meetingRepository, times(1)).markStopped(meeting);
      verify(videoServerService, times(1)).stopMeeting(meetingId.toString());
      org.mockito.ArgumentCaptor<SystemEvent> inserted =
          org.mockito.ArgumentCaptor.forClass(SystemEvent.class);
      verify(chatMessageService).insertSystemEvent(inserted.capture());
      assertEquals("MEETING_ENDED", inserted.getValue().getType());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString()),
              MeetingStopped.create()
                  .meetingId(meetingId)
                  .endedBy(user1Id)
                  .systemEventId(inserted.getValue().getId())
                  .systemEventCreatedAt(endedAt)
                  .durationSec(1800L));
    }

    @Test
    @DisplayName("Stops a one-to-one meeting that is already stopped")
    void stopOneToOneMeeting_testOkAlreadyStopped() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .active(false);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.update(meeting)).thenReturn(meeting);
      Room room =
          Room.create()
              .id(roomId.toString())
              .meetingId(meetingId.toString())
              .type(RoomType.ONE_TO_ONE)
              .subscriptions(
                  List.of(
                      Subscription.create().userId(user1Id.toString()),
                      Subscription.create().userId(user2Id.toString())));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.of(room));

      Meeting meetingDto = meetingService.stopMeeting(currentUser, meetingId);

      assertEquals(meetingId.toString(), meetingDto.getId());
      verify(videoServerService, times(1)).stopMeeting(meetingId.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString()),
              MeetingStopped.create().meetingId(meetingId).endedBy(user1Id));
      verify(chatMessageService, never()).insertSystemEvent(any(SystemEvent.class));
    }

    @Test
    @DisplayName("Stops a meeting that does not exist")
    void stopMeeting_testErrorMeetingNotExists() {
      when(meetingRepository.getById(meeting1Id.toString())).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () -> meetingService.stopMeeting(UserPrincipal.create(user1Id), meeting1Id));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting with id '%s' not found", meeting1Id),
          exception.getMessage());

      verify(meetingRepository, times(1)).getById(meeting1Id.toString());
      verifyNoMoreInteractions(meetingRepository);
      verifyNoInteractions(
          membersService,
          participantRepository,
          videoServerService,
          eventDispatcher,
          roomAccess,
          roomRepository);
    }
  }

  @Nested
  @DisplayName("List meetings tests")
  class ListMeetingTests {

    @Test
    @DisplayName("Returns all meetings of a user with all participants")
    void listMeeting_testOk() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      List<UUID> roomsIds = List.of(room1Id, room2Id, room3Id);
      when(roomRepository.getIdsByUserId(currentUser.getId()))
          .thenReturn(roomsIds.stream().map(UUID::toString).toList());
      when(meetingRepository.getByRoomsIds(
              List.of(room1Id.toString(), room2Id.toString(), room3Id.toString())))
          .thenReturn(List.of(meeting1, meeting2));

      List<Meeting> meetings = meetingService.getMeetings(currentUser);

      assertNotNull(meetings);
      assertEquals(2, meetings.size());
      Meeting meeting1Dto = meetings.get(0);
      assertEquals(meeting1Id.toString(), meeting1Dto.getId());
      assertEquals(room1Id.toString(), meeting1Dto.getRoomId());
      assertNotNull(meeting1Dto.getParticipants());
      assertEquals(3, meeting1Dto.getParticipants().size());
      assertEquals(
          1,
          meeting1Dto.getParticipants().stream()
              .filter(p -> user1Id.toString().equals(p.getUserId()))
              .count());
      assertEquals(
          1,
          meeting1Dto.getParticipants().stream()
              .filter(p -> user2Id.toString().equals(p.getUserId()))
              .count());
      assertEquals(
          1,
          meeting1Dto.getParticipants().stream()
              .filter(p -> user3Id.toString().equals(p.getUserId()))
              .count());
      Optional<Participant> participant1 =
          meeting1Dto.getParticipants().stream()
              .filter(p -> user1Id.toString().equals(p.getUserId()))
              .findAny();
      assertTrue(participant1.isPresent());
      assertEquals(user1Id.toString(), participant1.get().getUserId());
      assertEquals(session1User1Id.toString(), participant1.get().getQueueId());
      assertTrue(participant1.get().hasVideoStreamOn());
      assertTrue(participant1.get().hasAudioStreamOn());

      Meeting meeting2Dto = meetings.get(1);
      assertEquals(meeting2Id.toString(), meeting2Dto.getId());
      assertEquals(room2Id.toString(), meeting2Dto.getRoomId());
      assertNotNull(meeting2Dto.getParticipants());
      assertEquals(2, meeting2Dto.getParticipants().size());
      assertEquals(
          1,
          meeting2Dto.getParticipants().stream()
              .filter(p -> user1Id.toString().equals(p.getUserId()))
              .count());
      assertEquals(
          1,
          meeting2Dto.getParticipants().stream()
              .filter(p -> user3Id.toString().equals(p.getUserId()))
              .count());
      participant1 =
          meeting2Dto.getParticipants().stream()
              .filter(p -> user1Id.toString().equals(p.getUserId()))
              .findAny();
      assertTrue(participant1.isPresent());
      assertEquals(user1Id.toString(), participant1.get().getUserId());
      assertEquals(session1User1Id.toString(), participant1.get().getQueueId());
      assertTrue(participant1.get().hasVideoStreamOn());
      assertTrue(participant1.get().hasAudioStreamOn());

      verify(roomRepository, times(1)).getIdsByUserId(currentUser.getId());
      verify(meetingRepository, times(1))
          .getByRoomsIds(List.of(room1Id.toString(), room2Id.toString(), room3Id.toString()));
      verifyNoMoreInteractions(roomAccess, roomRepository, meetingRepository);
      verifyNoInteractions(membersService, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If rooms, which user is member of, hasn't any meetings, it returns an empty list")
    void listMeeting_testUserRoomsHasNoMeetings() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      when(roomRepository.getIdsByUserId(currentUser.getId()))
          .thenReturn(List.of(room1Id.toString(), room2Id.toString(), room3Id.toString()));
      when(meetingRepository.getByRoomsIds(
              List.of(room1Id.toString(), room2Id.toString(), room3Id.toString())))
          .thenReturn(List.of());

      List<Meeting> meetings = meetingService.getMeetings(currentUser);

      assertNotNull(meetings);
      assertEquals(0, meetings.size());

      verify(roomRepository, times(1)).getIdsByUserId(currentUser.getId());
      verify(meetingRepository, times(1))
          .getByRoomsIds(List.of(room1Id.toString(), room2Id.toString(), room3Id.toString()));
      verifyNoMoreInteractions(roomAccess, roomRepository, meetingRepository);
      verifyNoInteractions(membersService, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If the user is not a member of any room, it returns an empty list")
    void listMeeting_testUserHasNotRooms() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);

      when(roomRepository.getIdsByUserId(currentUser.getId())).thenReturn(List.of());
      when(meetingRepository.getByRoomsIds(List.of())).thenReturn(List.of());

      List<Meeting> meetings = meetingService.getMeetings(currentUser);

      assertNotNull(meetings);
      assertEquals(0, meetings.size());
      verify(roomRepository, times(1)).getIdsByUserId(currentUser.getId());
      verify(meetingRepository, times(1)).getByRoomsIds(List.of());
      verifyNoMoreInteractions(roomAccess, roomRepository, meetingRepository);
      verifyNoInteractions(membersService, videoServerService, eventDispatcher);
    }
  }

  @Nested
  @DisplayName("Get meeting by id tests")
  class GetMeetingByIdTests {

    @Test
    @DisplayName("Returns the required meeting with all participants")
    void getMeetingById_testOk() {
      when(meetingRepository.getById(meeting1Id.toString())).thenReturn(Optional.of(meeting1));
      when(membersService.getSubscription(user1Id, room1Id))
          .thenReturn(Optional.of(Subscription.create()));

      Meeting meetingDto = meetingService.getMeetingById(meeting1Id, UserPrincipal.create(user1Id));

      assertNotNull(meetingDto);
      assertEquals(meeting1Id.toString(), meetingDto.getId());
      assertEquals(room1Id.toString(), meetingDto.getRoomId());
      assertNotNull(meetingDto.getParticipants());
      assertEquals(3, meetingDto.getParticipants().size());
      assertEquals(
          1,
          meetingDto.getParticipants().stream()
              .filter(p -> user1Id.toString().equals(p.getUserId()))
              .count());
      assertEquals(
          1,
          meetingDto.getParticipants().stream()
              .filter(p -> user2Id.toString().equals(p.getUserId()))
              .count());
      assertEquals(
          1,
          meetingDto.getParticipants().stream()
              .filter(p -> user3Id.toString().equals(p.getUserId()))
              .count());
      Optional<Participant> participant1 =
          meetingDto.getParticipants().stream()
              .filter(p -> user1Id.toString().equals(p.getUserId()))
              .findAny();
      assertTrue(participant1.isPresent());
      assertEquals(user1Id.toString(), participant1.get().getUserId());
      assertEquals(session1User1Id.toString(), participant1.get().getQueueId());
      assertTrue(participant1.get().hasVideoStreamOn());
      assertTrue(participant1.get().hasAudioStreamOn());

      verify(meetingRepository, times(1)).getById(meeting1Id.toString());
      verify(membersService, times(1)).getSubscription(user1Id, room1Id);
      verifyNoMoreInteractions(meetingRepository, membersService);
      verifyNoInteractions(roomAccess, roomRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName(
        "If the authenticated user isn't a room meeting member, it throws a 'forbidden' exception")
    void getMeetingById_testUserNotRoomMeetingMember() {
      when(meetingRepository.getById(meeting1Id.toString())).thenReturn(Optional.of(meeting1));
      when(membersService.getSubscription(user1Id, room1Id)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              ForbiddenException.class,
              () -> meetingService.getMeetingById(meeting1Id, UserPrincipal.create(user1Id)));

      assertEquals(Status.FORBIDDEN.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.FORBIDDEN.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Forbidden - User '%s' hasn't access to the meeting with id '%s'",
              user1Id, meeting1Id),
          exception.getMessage());

      verify(meetingRepository, times(1)).getById(meeting1Id.toString());
      verify(membersService, times(1)).getSubscription(user1Id, room1Id);
      verifyNoMoreInteractions(meetingRepository, membersService);
      verifyNoInteractions(roomAccess, roomRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If the meeting doesn't exists, it throws a 'not found' exception")
    void getMeetingById_testMeetingNotExists() {
      when(meetingRepository.getById(meeting1Id.toString())).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () -> meetingService.getMeetingById(meeting1Id, UserPrincipal.create(user1Id)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting with id '%s' not found", meeting1Id),
          exception.getMessage());

      verify(meetingRepository, times(1)).getById(meeting1Id.toString());
      verifyNoMoreInteractions(meetingRepository);
      verifyNoInteractions(
          roomAccess, roomRepository, membersService, videoServerService, eventDispatcher);
    }
  }

  @Nested
  @DisplayName("Get meeting entity tests")
  class GetMeetingEntityTests {

    @Test
    @DisplayName("Returns the required meeting entity with all participants")
    void getMeetingEntity_TestOk() {
      when(meetingRepository.getById(meeting1Id.toString())).thenReturn(Optional.of(meeting1));

      Optional<Meeting> meeting = meetingService.getMeetingEntity(meeting1Id);
      assertTrue(meeting.isPresent());
      assertEquals(meeting1Id.toString(), meeting.get().getId());
      assertEquals(room1Id.toString(), meeting.get().getRoomId());
      assertNotNull(meeting.get().getParticipants());
      assertEquals(3, meeting.get().getParticipants().size());
      assertEquals(
          1,
          meeting.get().getParticipants().stream()
              .filter(p -> user1Id.toString().equals(p.getUserId()))
              .count());
      assertEquals(
          1,
          meeting.get().getParticipants().stream()
              .filter(p -> user2Id.toString().equals(p.getUserId()))
              .count());
      assertEquals(
          1,
          meeting.get().getParticipants().stream()
              .filter(p -> user3Id.toString().equals(p.getUserId()))
              .count());
      Optional<Participant> participant1 =
          meeting.get().getParticipants().stream()
              .filter(p -> user1Id.toString().equals(p.getUserId()))
              .findAny();
      assertTrue(participant1.isPresent());
      assertEquals(user1Id.toString(), participant1.get().getUserId());
      assertEquals(session1User1Id.toString(), participant1.get().getQueueId());
      assertTrue(participant1.get().hasVideoStreamOn());
      assertTrue(participant1.get().hasAudioStreamOn());

      verify(meetingRepository, times(1)).getById(meeting1Id.toString());
      verifyNoMoreInteractions(meetingRepository);
      verifyNoInteractions(
          membersService, roomAccess, roomRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If the meeting doesn't exists, it throws a 'not found' exception")
    void getMeetingEntity_testMeetingNotExists() {
      when(meetingRepository.getById(meeting1Id.toString())).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () -> meetingService.getMeetingById(meeting1Id, UserPrincipal.create(user1Id)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting with id '%s' not found", meeting1Id),
          exception.getMessage());

      verify(meetingRepository, times(1)).getById(meeting1Id.toString());
      verifyNoMoreInteractions(meetingRepository);
      verifyNoInteractions(
          membersService, roomAccess, roomRepository, videoServerService, eventDispatcher);
    }
  }

  @Nested
  @DisplayName("Get meeting by room id tests")
  class GetMeetingByRoomIdTests {

    @Test
    @DisplayName("Returns the meeting of the required with all participants")
    void getMeetingByRoomId_testOk() {
      when(meetingRepository.getByRoomId(room1Id.toString())).thenReturn(Optional.of(meeting1));

      Meeting meetingDto =
          meetingService.getMeetingByRoomId(room1Id, UserPrincipal.create(user1Id));

      assertNotNull(meetingDto);
      assertEquals(meeting1Id.toString(), meetingDto.getId());
      assertEquals(room1Id.toString(), meetingDto.getRoomId());
      assertNotNull(meetingDto.getParticipants());
      assertEquals(3, meetingDto.getParticipants().size());
      assertEquals(
          1,
          meetingDto.getParticipants().stream()
              .filter(p -> user1Id.toString().equals(p.getUserId()))
              .count());
      assertEquals(
          1,
          meetingDto.getParticipants().stream()
              .filter(p -> user2Id.toString().equals(p.getUserId()))
              .count());
      assertEquals(
          1,
          meetingDto.getParticipants().stream()
              .filter(p -> user3Id.toString().equals(p.getUserId()))
              .count());
      Optional<Participant> participant1 =
          meetingDto.getParticipants().stream()
              .filter(p -> user1Id.toString().equals(p.getUserId()))
              .findAny();
      assertTrue(participant1.isPresent());
      assertEquals(user1Id.toString(), participant1.get().getUserId());
      assertEquals(session1User1Id.toString(), participant1.get().getQueueId());
      assertTrue(participant1.get().hasVideoStreamOn());
      assertTrue(participant1.get().hasAudioStreamOn());

      verify(roomAccess, times(1)).requireMember(room1Id, UserPrincipal.create(user1Id));
      verify(meetingRepository, times(1)).getByRoomId(room1Id.toString());
      verifyNoMoreInteractions(meetingRepository, roomAccess);
      verifyNoInteractions(membersService, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If the room meeting doesn't exists, it throws a 'not found' exception")
    void getMeetingByRoomId_testMeetingNotExists() {
      when(meetingRepository.getByRoomId(room1Id.toString())).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () -> meetingService.getMeetingByRoomId(room1Id, UserPrincipal.create(user1Id)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting of the room with id '%s' doesn't exist", room1Id),
          exception.getMessage());

      verify(roomAccess, times(1)).requireMember(room1Id, UserPrincipal.create(user1Id));
      verify(meetingRepository, times(1)).getByRoomId(room1Id.toString());
      verifyNoMoreInteractions(roomAccess, meetingRepository);
      verifyNoInteractions(membersService, videoServerService, eventDispatcher);
    }
  }

  @Nested
  @DisplayName("Delete meeting by id tests")
  class DeleteMeetingByIdTests {

    @Test
    @DisplayName("Deletes the requested meeting")
    void deleteMeetingById_testOk() {
      when(meetingRepository.getById(meeting1Id.toString())).thenReturn(Optional.of(meeting1));
      when(roomAccess.loadForMember(room1Id, UserPrincipal.create(user1Id))).thenReturn(room1);

      meetingService.deleteMeetingById(meeting1Id, UserPrincipal.create(user1Id));

      verify(meetingRepository, times(1)).getById(meeting1Id.toString());
      verify(meetingRepository, times(1)).delete(meeting1);
      verify(roomAccess, times(1)).loadForMember(room1Id, UserPrincipal.create(user1Id));
      verify(videoServerService, times(1)).stopMeeting(meeting1Id.toString());
      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              List.of(user1Id.toString(), user2Id.toString(), user3Id.toString()),
              MeetingDeleted.create().meetingId(meeting1Id));
      verifyNoMoreInteractions(
          meetingRepository, roomAccess, roomRepository, videoServerService, eventDispatcher);
      verifyNoInteractions(membersService);
    }

    @Test
    @DisplayName("If the meeting doesn't exist, it throws a 'not found' exception")
    void deleteMeetingById_testMeetingNotExists() {
      when(meetingRepository.getById(meeting1Id.toString())).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () -> meetingService.deleteMeetingById(meeting1Id, UserPrincipal.create(user1Id)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting with id '%s' not found", meeting1Id),
          exception.getMessage());

      verify(meetingRepository, times(1)).getById(meeting1Id.toString());
      verifyNoMoreInteractions(meetingRepository);
      verifyNoInteractions(
          roomAccess, roomRepository, membersService, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName(
        "If the authenticated user isn't a room meeting member, it throws a 'forbidden' exception")
    void getMeetingById_testUserNotRoomMeetingMember() {
      when(meetingRepository.getById(meeting1Id.toString())).thenReturn(Optional.of(meeting1));
      when(membersService.getSubscription(user1Id, room1Id)).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              ForbiddenException.class,
              () -> meetingService.getMeetingById(meeting1Id, UserPrincipal.create(user1Id)));

      assertEquals(Status.FORBIDDEN.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.FORBIDDEN.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format(
              "Forbidden - User '%s' hasn't access to the meeting with id '%s'",
              user1Id, meeting1Id),
          exception.getMessage());

      verify(meetingRepository, times(1)).getById(meeting1Id.toString());
      verify(membersService, times(1)).getSubscription(user1Id, room1Id);
      verifyNoMoreInteractions(meetingRepository, membersService);
      verifyNoInteractions(roomAccess, roomRepository, videoServerService, eventDispatcher);
    }

    @Test
    @DisplayName("If the meeting doesn't exists, it throws a 'not found' exception")
    void getMeetingById_testMeetingNotExists() {
      when(meetingRepository.getById(meeting1Id.toString())).thenReturn(Optional.empty());

      ChatsHttpException exception =
          assertThrows(
              NotFoundException.class,
              () -> meetingService.getMeetingById(meeting1Id, UserPrincipal.create(user1Id)));

      assertEquals(Status.NOT_FOUND.getStatusCode(), exception.getHttpStatusCode());
      assertEquals(Status.NOT_FOUND.getReasonPhrase(), exception.getHttpStatusPhrase());
      assertEquals(
          String.format("Not Found - Meeting with id '%s' not found", meeting1Id),
          exception.getMessage());

      verify(meetingRepository, times(1)).getById(meeting1Id.toString());
      verifyNoMoreInteractions(meetingRepository);
      verifyNoInteractions(
          roomAccess, roomRepository, membersService, videoServerService, eventDispatcher);
    }
  }

  @Nested
  @DisplayName("System event actor tests")
  class SystemEventActorTests {

    private final OffsetDateTime persistedAt = OffsetDateTime.parse("2026-10-23T09:00:00.123456Z");

    @BeforeEach
    void insertSetsCreatedAt() {
      when(chatMessageService.insertSystemEvent(any(SystemEvent.class)))
          .thenAnswer(i -> i.<SystemEvent>getArgument(0).createdAt(persistedAt));
    }

    private <T extends com.zextras.carbonio.async.model.DomainEvent> T dispatched(Class<T> type) {
      org.mockito.ArgumentCaptor<T> captor = org.mockito.ArgumentCaptor.forClass(type);
      verify(eventDispatcher).sendToUserExchange(anyList(), captor.capture());
      return captor.getValue();
    }

    private Map<String, Object> readContent(SystemEvent event) {
      try {
        return new com.fasterxml.jackson.databind.ObjectMapper()
            .readValue(
                event.getContent(),
                new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }

    private SystemEvent capturedEvent() {
      org.mockito.ArgumentCaptor<SystemEvent> captor =
          org.mockito.ArgumentCaptor.forClass(SystemEvent.class);
      verify(chatMessageService).insertSystemEvent(captor.capture());
      return captor.getValue();
    }

    @Test
    @DisplayName("MEETING_STARTED actor is the user who started the meeting")
    void startedActor() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id).name("bob");
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .active(false);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.markStarted(any(Meeting.class)))
          .thenAnswer(i -> Optional.of(i.getArgument(0)));
      when(roomAccess.loadForMember(roomId, currentUser))
          .thenReturn(
              Room.create()
                  .id(roomId.toString())
                  .type(RoomType.ONE_TO_ONE)
                  .meetingId(meetingId.toString())
                  .subscriptions(
                      List.of(
                          Subscription.create().userId(user1Id.toString()),
                          Subscription.create().userId(user2Id.toString()))));

      meetingService.startMeeting(currentUser, meetingId);

      SystemEvent event = capturedEvent();
      assertEquals("MEETING_STARTED", event.getType());
      assertEquals(user1Id.toString(), event.getActorId());
      assertEquals(roomId.toString(), event.getRoomId());
      MeetingStarted started = dispatched(MeetingStarted.class);
      assertEquals(event.getId(), started.getSystemEventId());
      assertEquals(persistedAt, started.getSystemEventCreatedAt());
      assertEquals(event.getActorId(), started.getStarterUser().toString());
    }

    @Test
    @DisplayName("MEETING_ENDED actor is the user who stopped the meeting")
    void endedActor() {
      UserPrincipal currentUser = UserPrincipal.create(user2Id);
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .startedAt(OffsetDateTime.parse("2026-10-23T08:57:55Z"))
              .active(true);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.update(any(Meeting.class))).thenAnswer(i -> i.getArgument(0));
      Room room =
          Room.create()
              .id(roomId.toString())
              .meetingId(meetingId.toString())
              .type(RoomType.ONE_TO_ONE)
              .subscriptions(
                  List.of(
                      Subscription.create().userId(user1Id.toString()).owner(true),
                      Subscription.create().userId(user2Id.toString())));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.of(room));

      meetingService.stopMeeting(currentUser, meetingId);

      SystemEvent event = capturedEvent();
      assertEquals("MEETING_ENDED", event.getType());
      assertEquals(user2Id.toString(), event.getActorId());
      verify(chatMessageService).updateSystemEvent(event);
      Map<String, Object> content = readContent(event);
      assertEquals(125, ((Number) content.get("durationSec")).longValue());
      assertEquals(
          OffsetDateTime.parse("2026-10-23T08:57:55Z").toInstant().toEpochMilli(),
          ((Number) content.get("startedAt")).longValue());
      assertEquals(user2Id.toString(), content.get("endedBy"));
      assertEquals(meetingId.toString(), content.get("meetingId"));
      MeetingStopped stopped = dispatched(MeetingStopped.class);
      assertEquals(event.getId(), stopped.getSystemEventId());
      assertEquals(persistedAt, stopped.getSystemEventCreatedAt());
      assertEquals(((Number) content.get("durationSec")).longValue(), stopped.getDurationSec());
      assertEquals(event.getActorId(), stopped.getEndedBy().toString());
    }

    @Test
    @DisplayName("MEETING_DECLINED actor is the user who declined the meeting")
    void declinedActor() {
      UUID roomId = UUID.randomUUID();
      UUID meetingId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .id(meetingId.toString())
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .active(true);
      meeting.participants(
          List.of(
              ParticipantBuilder.create(meeting, user1Id.toString())
                  .queueId(session1User1Id)
                  .build(),
              ParticipantBuilder.create(meeting, user3Id.toString())
                  .queueId(session1User3Id)
                  .build()));
      Room room =
          Room.create()
              .id(roomId.toString())
              .type(RoomType.ONE_TO_ONE)
              .meetingId(meetingId.toString());
      UserPrincipal decliner = UserPrincipal.create(user2Id).name("alice");
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(roomAccess.loadForMember(roomId, decliner)).thenReturn(room);

      meetingService.declineMeeting(meetingId, decliner);

      SystemEvent event = capturedEvent();
      assertEquals("MEETING_DECLINED", event.getType());
      assertEquals(user2Id.toString(), event.getActorId());
      MeetingDeclined declined = dispatched(MeetingDeclined.class);
      assertEquals(event.getId(), declined.getSystemEventId());
      assertEquals(persistedAt, declined.getSystemEventCreatedAt());
      assertEquals(event.getActorId(), declined.getUserId().toString());
    }

    @Test
    @DisplayName("Group meeting events carry the author but no system event id")
    void groupMeetingEventsOmitSystemEventId() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .id(meetingId.toString())
              .startedAt(OffsetDateTime.parse("2022-01-01T10:00:00Z"))
              .active(false);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.markStarted(any(Meeting.class)))
          .thenAnswer(i -> Optional.of(i.getArgument(0)));
      when(meetingRepository.update(any(Meeting.class))).thenAnswer(i -> i.getArgument(0));
      when(roomAccess.loadForMember(roomId, currentUser))
          .thenReturn(
              Room.create()
                  .id(roomId.toString())
                  .type(RoomType.GROUP)
                  .meetingId(meetingId.toString())
                  .subscriptions(
                      List.of(
                          Subscription.create().userId(user1Id.toString()),
                          Subscription.create().userId(user2Id.toString()))));
      Room room =
          Room.create()
              .id(roomId.toString())
              .meetingId(meetingId.toString())
              .type(RoomType.GROUP)
              .subscriptions(
                  List.of(
                      Subscription.create().userId(user1Id.toString()).owner(true),
                      Subscription.create().userId(user2Id.toString())));
      when(roomRepository.getById(roomId.toString())).thenReturn(Optional.of(room));

      meetingService.startMeeting(currentUser, meetingId);
      meetingService.stopMeeting(currentUser, meetingId);

      verify(chatMessageService, never()).insertSystemEvent(any(SystemEvent.class));
      org.mockito.ArgumentCaptor<com.zextras.carbonio.async.model.DomainEvent> events =
          org.mockito.ArgumentCaptor.forClass(com.zextras.carbonio.async.model.DomainEvent.class);
      verify(eventDispatcher, times(2)).sendToUserExchange(anyList(), events.capture());
      MeetingStarted started = (MeetingStarted) events.getAllValues().get(0);
      MeetingStopped stopped = (MeetingStopped) events.getAllValues().get(1);
      assertNull(started.getSystemEventId());
      assertNull(started.getSystemEventCreatedAt());
      assertEquals(user1Id, started.getStarterUser());
      assertNull(stopped.getSystemEventId());
      assertNull(stopped.getSystemEventCreatedAt());
      assertEquals(user1Id, stopped.getEndedBy());
    }

    @Test
    @DisplayName("Group decline carries no system event id")
    void groupDeclineOmitsSystemEventId() {
      UUID roomId = UUID.randomUUID();
      UUID meetingId = UUID.randomUUID();
      Meeting meeting =
          Meeting.create()
              .id(meetingId.toString())
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .active(true);
      meeting.participants(
          List.of(
              ParticipantBuilder.create(meeting, user1Id.toString())
                  .queueId(session1User1Id)
                  .build()));
      Room room =
          Room.create().id(roomId.toString()).type(RoomType.GROUP).meetingId(meetingId.toString());
      UserPrincipal decliner = UserPrincipal.create(user2Id).name("alice");
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(roomAccess.loadForMember(roomId, decliner)).thenReturn(room);

      meetingService.declineMeeting(meetingId, decliner);

      verify(chatMessageService, never()).insertSystemEvent(any(SystemEvent.class));
      MeetingDeclined declined = dispatched(MeetingDeclined.class);
      assertNull(declined.getSystemEventId());
      assertNull(declined.getSystemEventCreatedAt());
      assertEquals(user2Id, declined.getUserId());
    }
  }

  @Nested
  @DisplayName("Decline meeting audience tests")
  class DeclineMeetingAudienceTests {

    private Meeting meetingWith(UUID meetingId, UUID roomId, List<UUID> participantIds) {
      Meeting meeting =
          Meeting.create()
              .id(meetingId.toString())
              .roomId(roomId.toString())
              .name("test")
              .meetingType(MeetingType.PERMANENT)
              .active(true);
      meeting.participants(
          participantIds.stream()
              .map(
                  id ->
                      ParticipantBuilder.create(meeting, id.toString())
                          .queueId(UUID.randomUUID())
                          .build())
              .toList());
      return meeting;
    }

    @Test
    @DisplayName("MeetingDeclined reaches the participants and the decliner")
    void declineReachesParticipantsAndDecliner() {
      UUID roomId = UUID.randomUUID();
      UUID meetingId = UUID.randomUUID();
      Meeting meeting = meetingWith(meetingId, roomId, List.of(user1Id, user3Id));
      Room room =
          Room.create().id(roomId.toString()).type(RoomType.GROUP).meetingId(meetingId.toString());
      UserPrincipal decliner = UserPrincipal.create(user2Id).name("alice");
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(roomAccess.loadForMember(roomId, decliner)).thenReturn(room);

      meetingService.declineMeeting(meetingId, decliner);

      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              eq(List.of(user1Id.toString(), user3Id.toString(), user2Id.toString())),
              any(MeetingDeclined.class));
    }

    @Test
    @DisplayName("A decliner who is already a participant receives MeetingDeclined once")
    void declineByParticipantIsNotDuplicated() {
      UUID roomId = UUID.randomUUID();
      UUID meetingId = UUID.randomUUID();
      Meeting meeting = meetingWith(meetingId, roomId, List.of(user1Id, user2Id));
      Room room =
          Room.create().id(roomId.toString()).type(RoomType.GROUP).meetingId(meetingId.toString());
      UserPrincipal decliner = UserPrincipal.create(user2Id).name("alice");
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(roomAccess.loadForMember(roomId, decliner)).thenReturn(room);

      meetingService.declineMeeting(meetingId, decliner);

      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              eq(List.of(user1Id.toString(), user2Id.toString())), any(MeetingDeclined.class));
    }

    @Test
    @DisplayName("In a one-to-one room MeetingDeclined also reaches the room members")
    void declineInOneToOneReachesRoomMembers() {
      UUID roomId = UUID.randomUUID();
      UUID meetingId = UUID.randomUUID();
      Meeting meeting = meetingWith(meetingId, roomId, List.of());
      Room room =
          Room.create()
              .id(roomId.toString())
              .type(RoomType.ONE_TO_ONE)
              .meetingId(meetingId.toString());
      room.subscriptions(
          List.of(
              Subscription.create(room, user1Id.toString()),
              Subscription.create(room, user2Id.toString())));
      UserPrincipal decliner = UserPrincipal.create(user2Id).name("alice");
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(roomAccess.loadForMember(roomId, decliner)).thenReturn(room);

      meetingService.declineMeeting(meetingId, decliner);

      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              eq(List.of(user1Id.toString(), user2Id.toString())), any(MeetingDeclined.class));
    }

    @Test
    @DisplayName("In a one-to-one room each recipient of MeetingDeclined receives it once")
    void declineInOneToOneDoesNotDuplicateRecipients() {
      UUID roomId = UUID.randomUUID();
      UUID meetingId = UUID.randomUUID();
      Meeting meeting = meetingWith(meetingId, roomId, List.of(user1Id));
      Room room =
          Room.create()
              .id(roomId.toString())
              .type(RoomType.ONE_TO_ONE)
              .meetingId(meetingId.toString());
      room.subscriptions(
          List.of(
              Subscription.create(room, user1Id.toString()),
              Subscription.create(room, user2Id.toString())));
      UserPrincipal decliner = UserPrincipal.create(user2Id).name("alice");
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(roomAccess.loadForMember(roomId, decliner)).thenReturn(room);
      when(meetingRepository.update(any(Meeting.class))).thenAnswer(i -> i.getArgument(0));

      meetingService.declineMeeting(meetingId, decliner);

      verify(eventDispatcher, times(1))
          .sendToUserExchange(
              eq(List.of(user1Id.toString(), user2Id.toString())), any(MeetingDeclined.class));
      org.mockito.ArgumentCaptor<MeetingStopped> stopped =
          org.mockito.ArgumentCaptor.forClass(MeetingStopped.class);
      verify(eventDispatcher, times(1)).sendToUserExchange(anyList(), stopped.capture());
      assertNull(stopped.getValue().getSystemEventId());
      assertNull(stopped.getValue().getDurationSec());
    }
  }

  @Nested
  @DisplayName("Meeting duration metric tests")
  class MeetingDurationTests {

    private final OffsetDateTime startedAt = OffsetDateTime.parse("2022-01-01T10:30:00Z");

    private Timer timer(String type, String recorded) {
      return meterRegistry
          .get("carbonio.wsc.meetings.duration")
          .tag("type", type)
          .tag("recorded", recorded)
          .timer();
    }

    private Meeting meeting(UUID meetingId, UUID roomId, boolean active, MeetingType type) {
      return Meeting.create()
          .id(meetingId.toString())
          .roomId(roomId.toString())
          .name("test")
          .meetingType(type)
          .startedAt(active ? startedAt : null)
          .active(active);
    }

    private Room room(UUID meetingId, UUID roomId, RoomType type) {
      Room room = Room.create().id(roomId.toString()).type(type).meetingId(meetingId.toString());
      room.subscriptions(
          List.of(
              Subscription.create(room, user1Id.toString()).owner(true),
              Subscription.create(room, user2Id.toString())));
      return room;
    }

    private MeetingServiceImpl recordedService(boolean recorded) {
      return new MeetingServiceImpl(
          meetingRepository,
          roomAccess,
          roomRepository,
          membersService,
          participantRepository,
          videoServerService,
          eventDispatcher,
          chatMessageService,
          JsonMapper.builder().addModule(new JavaTimeModule()).build(),
          clock,
          chatsMetrics) {
        @Override
        protected boolean wasRecorded(Meeting meeting, OffsetDateTime sessionStartedAt) {
          return recorded && startedAt.equals(sessionStartedAt);
        }
      };
    }

    @Test
    @DisplayName("Stopping an active meeting records one sample of now minus startedAt")
    void stopMeeting_recordsDuration() {
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting = meeting(meetingId, roomId, true, MeetingType.PERMANENT);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.markStopped(meeting)).thenReturn(true);
      when(roomRepository.getById(roomId.toString()))
          .thenReturn(Optional.of(room(meetingId, roomId, RoomType.GROUP)));

      Meeting stopped = meetingService.stopMeeting(UserPrincipal.create(user1Id), meetingId);

      Timer recorded = timer("permanent", "false");
      assertEquals(1, recorded.count());
      assertEquals(1800.0, recorded.totalTime(TimeUnit.SECONDS));
      assertEquals(0, timer("permanent", "true").count());
      assertEquals(0, timer("scheduled", "false").count());
      assertFalse(stopped.getActive());
      assertNull(stopped.getStartedAt());
      verify(meetingRepository, never()).update(any(Meeting.class));
    }

    @Test
    @DisplayName("The recorded tag comes from the wasRecorded hook")
    void stopMeeting_recordedTrue() {
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting = meeting(meetingId, roomId, true, MeetingType.SCHEDULED);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.markStopped(meeting)).thenReturn(true);
      when(roomRepository.getById(roomId.toString()))
          .thenReturn(Optional.of(room(meetingId, roomId, RoomType.GROUP)));

      recordedService(true).stopMeeting(UserPrincipal.create(user1Id), meetingId);

      assertEquals(1, timer("scheduled", "true").count());
      assertEquals(0, timer("scheduled", "false").count());
    }

    @Test
    @DisplayName("A stop that lost the race records nothing")
    void stopMeeting_lostRace() {
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting = meeting(meetingId, roomId, true, MeetingType.PERMANENT);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.markStopped(meeting)).thenReturn(false);
      when(roomRepository.getById(roomId.toString()))
          .thenReturn(Optional.of(room(meetingId, roomId, RoomType.GROUP)));

      meetingService.stopMeeting(UserPrincipal.create(user1Id), meetingId);

      assertEquals(0, timer("permanent", "false").count());
    }

    @Test
    @DisplayName("Two stops of the same session record one sample")
    void stopMeeting_twiceRecordsOnce() {
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting first = meeting(meetingId, roomId, true, MeetingType.PERMANENT);
      Meeting second = meeting(meetingId, roomId, true, MeetingType.PERMANENT);
      when(meetingRepository.getById(meetingId.toString()))
          .thenReturn(Optional.of(first), Optional.of(second));
      when(meetingRepository.markStopped(any(Meeting.class))).thenReturn(true, false);
      when(roomRepository.getById(roomId.toString()))
          .thenReturn(Optional.of(room(meetingId, roomId, RoomType.GROUP)));

      meetingService.stopMeeting(UserPrincipal.create(user1Id), meetingId);
      meetingService.stopMeeting(UserPrincipal.create(user2Id), meetingId);

      assertEquals(1, timer("permanent", "false").count());
    }

    @Test
    @DisplayName("Stopping an already inactive meeting records nothing")
    void stopMeeting_inactiveRecordsNothing() {
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting = meeting(meetingId, roomId, false, MeetingType.PERMANENT);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(roomRepository.getById(roomId.toString()))
          .thenReturn(Optional.of(room(meetingId, roomId, RoomType.GROUP)));

      meetingService.stopMeeting(UserPrincipal.create(user1Id), meetingId);

      assertEquals(0, timer("permanent", "false").count());
    }

    @Test
    @DisplayName("Declining a one-to-one meeting with one participant ends the session")
    void declineMeeting_recordsDuration() {
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting = meeting(meetingId, roomId, true, MeetingType.PERMANENT);
      meeting.participants(
          List.of(
              ParticipantBuilder.create(meeting, user1Id.toString())
                  .queueId(UUID.randomUUID())
                  .build()));
      Room room = room(meetingId, roomId, RoomType.ONE_TO_ONE);
      UserPrincipal decliner = UserPrincipal.create(user2Id).name("alice");
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(roomAccess.loadForMember(roomId, decliner)).thenReturn(room);
      when(meetingRepository.markStopped(meeting)).thenReturn(true);

      meetingService.declineMeeting(meetingId, decliner);

      assertEquals(1, timer("permanent", "false").count());
      assertEquals(1800.0, timer("permanent", "false").totalTime(TimeUnit.SECONDS));
    }

    @Test
    @DisplayName("Deleting an active meeting ends the session before the row is deleted")
    void deleteMeeting_activeRecordsDuration() {
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting = meeting(meetingId, roomId, true, MeetingType.PERMANENT);
      Room room = room(meetingId, roomId, RoomType.GROUP);
      when(meetingRepository.markStopped(meeting)).thenReturn(true);

      recordedService(true).deleteMeeting(user1Id.toString(), meeting, room);

      assertEquals(1, timer("permanent", "true").count());
      assertEquals(1800.0, timer("permanent", "true").totalTime(TimeUnit.SECONDS));
      org.mockito.InOrder order = org.mockito.Mockito.inOrder(meetingRepository);
      order.verify(meetingRepository).markStopped(meeting);
      order.verify(meetingRepository).delete(meeting);
    }

    @Test
    @DisplayName("Releasing the resources of an active meeting records one sample")
    void releaseMeetingResources_activeRecordsDuration() {
      UUID meetingId = UUID.randomUUID();
      Meeting meeting = meeting(meetingId, UUID.randomUUID(), true, MeetingType.SCHEDULED);
      when(meetingRepository.markStopped(meeting)).thenReturn(true);

      meetingService.releaseMeetingResources(user1Id.toString(), meeting);

      assertEquals(1, timer("scheduled", "false").count());
    }

    @Test
    @DisplayName("Deleting an inactive meeting records nothing and does not touch the row state")
    void deleteMeeting_inactiveRecordsNothing() {
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting = meeting(meetingId, roomId, false, MeetingType.PERMANENT);

      meetingService.deleteMeeting(
          user1Id.toString(), meeting, room(meetingId, roomId, RoomType.GROUP));

      verify(meetingRepository, never()).markStopped(any(Meeting.class));
      assertEquals(0, timer("permanent", "false").count());
      assertEquals(0, timer("permanent", "true").count());
    }

    @Test
    @DisplayName("A session without a start time records nothing")
    void stopMeeting_nullStartedAtRecordsNothing() {
      UUID meetingId = UUID.randomUUID();
      UUID roomId = UUID.randomUUID();
      Meeting meeting = meeting(meetingId, roomId, true, MeetingType.PERMANENT).startedAt(null);
      when(meetingRepository.getById(meetingId.toString())).thenReturn(Optional.of(meeting));
      when(meetingRepository.markStopped(meeting)).thenReturn(true);
      when(roomRepository.getById(roomId.toString()))
          .thenReturn(Optional.of(room(meetingId, roomId, RoomType.GROUP)));

      meetingService.stopMeeting(UserPrincipal.create(user1Id), meetingId);

      assertEquals(0, timer("permanent", "false").count());
    }
  }
}
