// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.web.api;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zextras.carbonio.chats.api.MeetingsApi;
import com.zextras.carbonio.chats.core.data.entity.*;
import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.data.entity.Room;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.repository.ParticipantRepository;
import com.zextras.carbonio.chats.core.service.impl.ParticipantServiceImpl;
import com.zextras.carbonio.chats.it.annotations.ApiIntegrationTest;
import com.zextras.carbonio.chats.it.config.AppClock;
import com.zextras.carbonio.chats.it.entity.ParticipantBuilder;
import com.zextras.carbonio.chats.it.tools.ResteasyRequestDispatcher;
import com.zextras.carbonio.chats.it.tools.VideoServerMockServer;
import com.zextras.carbonio.chats.it.utils.IntegrationTestUtils;
import com.zextras.carbonio.chats.it.utils.IntegrationTestUtils.RoomMemberField;
import com.zextras.carbonio.chats.it.utils.MeetingTestUtils;
import com.zextras.carbonio.chats.it.utils.MockedAccount;
import com.zextras.carbonio.chats.it.utils.MockedAccount.MockedAccountType;
import com.zextras.carbonio.chats.model.AudioStreamSettingsDto;
import com.zextras.carbonio.chats.model.HandStatusDto;
import com.zextras.carbonio.chats.model.KickParticipantDto;
import com.zextras.carbonio.chats.model.MeetingDto;
import com.zextras.carbonio.chats.model.MeetingTypeDto;
import com.zextras.carbonio.chats.model.NewMeetingDataDto;
import com.zextras.carbonio.chats.model.ParticipantDto;
import com.zextras.carbonio.chats.model.RoomTypeDto;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.jboss.resteasy.mock.MockHttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockserver.model.HttpRequest;
import org.mockserver.verify.VerificationTimes;
import org.slf4j.LoggerFactory;

@ApiIntegrationTest
class MeetingApiIT {

  private final ResteasyRequestDispatcher dispatcher;
  private final ParticipantRepository participantRepository;
  private final MeetingTestUtils meetingTestUtils;
  private final ObjectMapper objectMapper;
  private final IntegrationTestUtils integrationTestUtils;
  private final VideoServerMockServer videoServerMockServer;
  private final Clock clock;

  public MeetingApiIT(
      MeetingsApi meetingsApi,
      ResteasyRequestDispatcher dispatcher,
      ParticipantRepository participantRepository,
      MeetingTestUtils meetingTestUtils,
      ObjectMapper objectMapper,
      IntegrationTestUtils integrationTestUtils,
      VideoServerMockServer videoServerMockServer,
      Clock clock) {
    this.dispatcher = dispatcher;
    this.participantRepository = participantRepository;
    this.meetingTestUtils = meetingTestUtils;
    this.objectMapper = objectMapper;
    this.integrationTestUtils = integrationTestUtils;
    this.videoServerMockServer = videoServerMockServer;
    this.clock = clock;
    this.dispatcher.getRegistry().addSingletonResource(meetingsApi);
  }

  @org.junit.jupiter.api.BeforeEach
  void setupActiveSessions() {
    meetingTestUtils.openVideoServerAvailability();
  }

  private void verifyRoomService(String method, String partialBody, VerificationTimes times) {
    videoServerMockServer.verify(
        videoServerMockServer.roomServiceRequest(method, partialBody), times);
  }

  private void verifyNoRoomService(String method) {
    videoServerMockServer.verify(
        videoServerMockServer.roomServiceRequest(method), VerificationTimes.exactly(0));
  }

  private void verifyRemoveParticipant(UUID meetingId, UUID userId) {
    verifyRoomService(
        VideoServerMockServer.REMOVE_PARTICIPANT,
        String.format(
            "{\"room\":\"%s\",\"identity\":\"%s\",\"revoke_token_ts\":\"${json-unit.any-number}\"}",
            MeetingTestUtils.sessionRoomOf(meetingId), userId),
        VerificationTimes.once());
  }

  private void verifyNoRemoveParticipant(UUID meetingId, UUID userId) {
    verifyRoomService(
        VideoServerMockServer.REMOVE_PARTICIPANT,
        String.format(
            "{\"room\":\"%s\",\"identity\":\"%s\"}",
            MeetingTestUtils.sessionRoomOf(meetingId), userId),
        VerificationTimes.exactly(0));
  }

  private void verifyDeleteRoom(UUID meetingId, VerificationTimes times) {
    verifyDeleteRoom(MeetingTestUtils.sessionRoomOf(meetingId), times);
  }

  private void verifyDeleteRoom(String room, VerificationTimes times) {
    verifyRoomService(
        VideoServerMockServer.DELETE_ROOM, String.format("{\"room\":\"%s\"}", room), times);
  }

  private static UUID user1Id;
  private static String user1Token;
  private static String user1Queue;
  private static UUID user2Id;
  private static String user2Token;
  private static String user2Queue;
  private static UUID user3Id;
  private static String user3Queue;
  private static UUID room1Id;
  private static UUID room2Id;
  private static UUID room3Id;

  @BeforeAll
  static void initAll() {
    user1Id = MockedAccount.getAccount(MockedAccountType.SNOOPY).getUUID();
    user1Token = MockedAccount.getAccount(MockedAccountType.SNOOPY).getToken();
    user1Queue = UUID.randomUUID().toString();
    user2Id = MockedAccount.getAccount(MockedAccountType.CHARLIE_BROWN).getUUID();
    user2Token = MockedAccount.getAccount(MockedAccountType.CHARLIE_BROWN).getToken();
    user2Queue = UUID.randomUUID().toString();
    user3Id = MockedAccount.getAccount(MockedAccountType.LUCY_VAN_PELT).getUUID();
    user3Queue = UUID.randomUUID().toString();
    room1Id = UUID.fromString("26c15cd7-619d-4cbd-a221-486efb1bfc9d");
    room2Id = UUID.fromString("0367dedb-a5d8-451f-bbc8-22e70d8a777a");
    room3Id = UUID.fromString("e110c21d-8c73-4096-b449-166264399ac8");
  }

  @Nested
  @DisplayName("Create meeting tests")
  class CreateMeetingTests {

    private static final String URL = "/meetings";

    @Test
    @DisplayName("Create a meeting from a roomId")
    void createMeetingRoom_testOk() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));

      MockHttpResponse response =
          dispatcher.post(
              URL,
              objectMapper.writeValueAsString(
                  NewMeetingDataDto.create()
                      .name("test")
                      .meetingType(MeetingTypeDto.PERMANENT)
                      .roomId(room1Id)),
              user1Token);
      assertEquals(200, response.getStatus());
      MeetingDto meeting =
          objectMapper.readValue(response.getContentAsString(), new TypeReference<>() {});
      assertEquals(room1Id, meeting.getRoomId());
      assertEquals(false, meeting.isActive());
      assertEquals(MeetingTypeDto.PERMANENT, meeting.getMeetingType());
      assertEquals("test", meeting.getName());
    }

    @Test
    @DisplayName("Fail to create meeting if already present")
    void createMeetingRoom_testKO() throws Exception {

      Room room =
          integrationTestUtils.generateAndSaveRoom(
              Room.create()
                  .id(room1Id.toString())
                  .type(RoomTypeDto.GROUP)
                  .name("room1")
                  .description("Room one"),
              List.of(
                  RoomMemberField.create().id(user1Id).owner(true),
                  RoomMemberField.create().id(user2Id),
                  RoomMemberField.create().id(user3Id)));
      UUID meeting1Id =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));
      integrationTestUtils.updateRoom(room.meetingId(meeting1Id.toString()));
      MockHttpResponse response =
          dispatcher.post(
              URL,
              objectMapper.writeValueAsString(
                  NewMeetingDataDto.create()
                      .name("test")
                      .meetingType(MeetingTypeDto.PERMANENT)
                      .roomId(room1Id)),
              user1Token);
      assertEquals(409, response.getStatus());
    }

    @Test
    @DisplayName("Create a meeting Bad Request")
    void createMeeting_testKO() throws Exception {
      MockHttpResponse response =
          dispatcher.post(
              URL,
              objectMapper.writeValueAsString(
                  NewMeetingDataDto.create().name("test").meetingType(MeetingTypeDto.SCHEDULED)),
              user1Token);
      assertEquals(400, response.getStatus());
    }
  }

  @Nested
  @DisplayName("Start meeting tests")
  class StartMeetingTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/start", meetingId);
    }

    @Test
    @DisplayName("Start a meeting")
    void startMeeting_testOk() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meeting1Id =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response = dispatcher.post(url(meeting1Id), user1Token);

      assertEquals(200, response.getStatus());
      MeetingDto meeting =
          objectMapper.readValue(response.getContentAsString(), new TypeReference<>() {});
      assertEquals(meeting1Id, meeting.getId());
      assertEquals(true, meeting.isActive());
      String sessionRoom =
          meetingTestUtils.getMeetingById(meeting1Id).orElseThrow().getSessionRoom();
      assertNotEquals(meeting1Id.toString(), sessionRoom);
      assertDoesNotThrow(() -> UUID.fromString(sessionRoom));
      verifyRoomService(
          VideoServerMockServer.CREATE_ROOM,
          String.format(
              "{\"name\":\"%s\",\"metadata\":\"{\\\"meetingId\\\":\\\"%s\\\"}\"}",
              sessionRoom, meeting1Id),
          VerificationTimes.once());
    }

    @Test
    @DisplayName("Start a meeting that is already started")
    void startMeeting_testIgnoreMeetingWhichIsAlreadyActive() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meeting1Id =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              MeetingType.PERMANENT,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)),
              true);

      MockHttpResponse response = dispatcher.post(url(meeting1Id), user1Token);

      assertEquals(200, response.getStatus());
      MeetingDto meeting =
          objectMapper.readValue(response.getContentAsString(), new TypeReference<>() {});
      assertEquals(meeting1Id, meeting.getId());
      assertEquals(true, meeting.isActive());
      verifyNoRoomService(VideoServerMockServer.CREATE_ROOM);
    }
  }

  @Nested
  @DisplayName("Stop meeting tests")
  class StopMeetingTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/stop", meetingId);
    }

    @Test
    @DisplayName("Stop a meeting")
    void stopMeeting_testOk() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meeting1Id =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              MeetingType.PERMANENT,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)),
              true);
      MockHttpResponse response = dispatcher.post(url(meeting1Id), user1Token);
      assertEquals(200, response.getStatus());
      verifyDeleteRoom(meeting1Id, VerificationTimes.once());
      verifyNoRoomService(VideoServerMockServer.REMOVE_PARTICIPANT);
      MeetingDto meeting =
          objectMapper.readValue(response.getContentAsString(), new TypeReference<>() {});
      assertEquals(meeting1Id, meeting.getId());
      assertEquals(false, meeting.isActive());
      assertEquals(0, meeting.getParticipants().size());
      assertNull(meetingTestUtils.getMeetingById(meeting1Id).orElseThrow().getSessionRoom());
    }

    @Test
    @DisplayName("A restarted meeting gets a new videoserver room, the stopped one is deleted")
    void stopMeeting_testOkRestartGetsANewRoom() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meeting1Id =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              MeetingType.PERMANENT,
              List.of(ParticipantBuilder.create(user1Id, user1Queue)),
              true);

      assertEquals(200, dispatcher.post(url(meeting1Id), user1Token).getStatus());
      assertEquals(
          200,
          dispatcher.post(String.format("/meetings/%s/start", meeting1Id), user1Token).getStatus());

      Meeting restarted = meetingTestUtils.getMeetingById(meeting1Id).orElseThrow();
      assertTrue(restarted.getActive());
      assertNotEquals(MeetingTestUtils.sessionRoomOf(meeting1Id), restarted.getSessionRoom());
      verifyDeleteRoom(meeting1Id, VerificationTimes.once());
      verifyRoomService(
          VideoServerMockServer.CREATE_ROOM,
          String.format("{\"name\":\"%s\"}", restarted.getSessionRoom()),
          VerificationTimes.once());
      verifyDeleteRoom(restarted.getSessionRoom(), VerificationTimes.exactly(0));
    }

    @Test
    @DisplayName("Stop a meeting whose videoserver room is already gone")
    void stopMeeting_testOkRoomAlreadyDeleted() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meeting1Id =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              MeetingType.PERMANENT,
              List.of(ParticipantBuilder.create(user1Id, user1Queue)),
              true);
      videoServerMockServer.mockRoomServiceError(
          VideoServerMockServer.DELETE_ROOM, 404, "not_found");

      MockHttpResponse response = dispatcher.post(url(meeting1Id), user1Token);

      assertEquals(200, response.getStatus());
      assertFalse(meetingTestUtils.getMeetingById(meeting1Id).orElseThrow().getActive());
      verifyDeleteRoom(meeting1Id, VerificationTimes.once());
    }

    @Test
    @DisplayName("Stop a meeting while the videoserver is unreachable")
    void stopMeeting_testOkVideoServerUnreachable() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meeting1Id =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              MeetingType.PERMANENT,
              List.of(ParticipantBuilder.create(user1Id, user1Queue)),
              true);
      videoServerMockServer.mockRoomServiceError(
          VideoServerMockServer.DELETE_ROOM, 503, "unavailable");

      MockHttpResponse response = dispatcher.post(url(meeting1Id), user1Token);

      assertEquals(200, response.getStatus());
      assertFalse(meetingTestUtils.getMeetingById(meeting1Id).orElseThrow().getActive());
      verifyDeleteRoom(meeting1Id, VerificationTimes.once());
    }

    @Test
    @DisplayName(
        "If the videoserver rejects the room deletion, the meeting is stopped anyway and the"
            + " failure is only logged")
    void stopMeeting_testOkVideoServerRejection() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meeting1Id =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              MeetingType.PERMANENT,
              List.of(ParticipantBuilder.create(user1Id, user1Queue)),
              true);
      videoServerMockServer.mockRoomServiceError(
          VideoServerMockServer.DELETE_ROOM, 500, "internal");

      MockHttpResponse response = dispatcher.post(url(meeting1Id), user1Token);

      assertEquals(200, response.getStatus());
      assertFalse(meetingTestUtils.getMeetingById(meeting1Id).orElseThrow().getActive());
      verifyDeleteRoom(meeting1Id, VerificationTimes.once());
    }
  }

  @Nested
  @DisplayName("List meetings tests")
  class ListMeetingTests {

    private static final String URL = "/meetings";

    @Test
    @DisplayName("Correctly gets the meetings of authenticated user")
    void listMeeting_testOk() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room2Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room2")
              .description("Room two"),
          List.of(
              RoomMemberField.create().id(user1Id),
              RoomMemberField.create().id(user2Id).owner(true),
              RoomMemberField.create().id(user3Id)));
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room3Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room3")
              .description("Room three"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meeting1Id =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));
      UUID meeting2Id =
          meetingTestUtils.generateAndSaveMeeting(
              room2Id,
              List.of(
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response = dispatcher.get(URL, user1Token);
      assertEquals(200, response.getStatus());
      List<MeetingDto> meetings =
          objectMapper.readValue(response.getContentAsString(), new TypeReference<>() {});
      assertNotNull(meetings);
      assertEquals(2, meetings.size());
      MeetingDto meeting1Dto =
          meetings.stream().filter(m -> m.getId().equals(meeting1Id)).findAny().orElseThrow();
      assertEquals(meeting1Id, meeting1Dto.getId());
      assertEquals(room1Id, meeting1Dto.getRoomId());
      assertNotNull(meeting1Dto.getParticipants());
      assertEquals(3, meeting1Dto.getParticipants().size());
      assertEquals(
          1,
          (int)
              meeting1Dto.getParticipants().stream()
                  .filter(p -> user1Id.equals(p.getUserId()))
                  .count());
      assertEquals(
          1,
          (int)
              meeting1Dto.getParticipants().stream()
                  .filter(p -> user2Id.equals(p.getUserId()))
                  .count());
      assertEquals(
          1,
          (int)
              meeting1Dto.getParticipants().stream()
                  .filter(p -> user3Id.equals(p.getUserId()))
                  .count());
      Optional<ParticipantDto> participant =
          meeting1Dto.getParticipants().stream()
              .filter(p -> user1Id.equals(p.getUserId()))
              .findAny();
      assertTrue(participant.isPresent());
      assertEquals(user1Id, participant.get().getUserId());

      MeetingDto meeting2Dto =
          meetings.stream().filter(m -> m.getId().equals(meeting2Id)).findAny().orElseThrow();
      assertEquals(meeting2Id, meeting2Dto.getId());
      assertEquals(room2Id, meeting2Dto.getRoomId());
      assertNotNull(meeting2Dto.getParticipants());
      assertEquals(2, meeting2Dto.getParticipants().size());
      assertEquals(
          1,
          (int)
              meeting2Dto.getParticipants().stream()
                  .filter(p -> user2Id.equals(p.getUserId()))
                  .count());
      assertEquals(
          1,
          (int)
              meeting2Dto.getParticipants().stream()
                  .filter(p -> user3Id.equals(p.getUserId()))
                  .count());
      participant =
          meeting2Dto.getParticipants().stream()
              .filter(p -> user2Id.equals(p.getUserId()))
              .findAny();
      assertTrue(participant.isPresent());
      assertEquals(user2Id, participant.get().getUserId());
    }

    @Test
    @DisplayName("If rooms, which user is member of, hasn't any meetings, it returns an empty list")
    void listMeeting_testUserRoomsHasNoMeetings() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room2Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room2")
              .description("Room two"),
          List.of(
              RoomMemberField.create().id(user1Id),
              RoomMemberField.create().id(user2Id).owner(true),
              RoomMemberField.create().id(user3Id)));
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room3Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room3")
              .description("Room three"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));

      MockHttpResponse response = dispatcher.get(URL, user1Token);
      assertEquals(200, response.getStatus());
      List<MeetingDto> meetings =
          objectMapper.readValue(response.getContentAsString(), new TypeReference<>() {});
      assertNotNull(meetings);
      assertEquals(0, meetings.size());
    }

    @Test
    @DisplayName("If the user is not a member of any room, correctly gets an empty list")
    void listMeeting_testUserHasNotRooms() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(
              RoomMemberField.create().id(user2Id).owner(true),
              RoomMemberField.create().id(user3Id)));
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room2Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room2")
              .description("Room two"),
          List.of(
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id).owner(true)));

      MockHttpResponse response = dispatcher.get(URL, user1Token);
      assertEquals(200, response.getStatus());
      List<MeetingDto> meetings =
          objectMapper.readValue(response.getContentAsString(), new TypeReference<>() {});
      assertNotNull(meetings);
      assertEquals(0, meetings.size());
    }

    @Test
    @DisplayName("If the user isn’t authenticated then it returns a status code 401")
    void listMeeting_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response = dispatcher.get(URL, null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }
  }

  @Nested
  @DisplayName("Get meeting by id tests")
  class GetMeetingByIdTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s", meetingId);
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, correctly returns the meeting information with participants")
    void getMeetingById_testOk() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response = dispatcher.get(url(meetingId), user1Token);

      assertEquals(200, response.getStatus());
      MeetingDto meetingDto =
          objectMapper.readValue(response.getContentAsString(), MeetingDto.class);
      assertNotNull(meetingDto);
      assertEquals(meetingId, meetingDto.getId());
      assertEquals(room1Id, meetingDto.getRoomId());
      assertNotNull(meetingDto.getParticipants());
      assertEquals(3, meetingDto.getParticipants().size());
      assertEquals(
          1,
          (int)
              meetingDto.getParticipants().stream()
                  .filter(p -> user1Id.equals(p.getUserId()))
                  .count());
      assertEquals(
          1,
          (int)
              meetingDto.getParticipants().stream()
                  .filter(p -> user2Id.equals(p.getUserId()))
                  .count());
      assertEquals(
          1,
          (int)
              meetingDto.getParticipants().stream()
                  .filter(p -> user3Id.equals(p.getUserId()))
                  .count());
      Optional<ParticipantDto> participant1 =
          meetingDto.getParticipants().stream()
              .filter(p -> user1Id.equals(p.getUserId()))
              .findAny();
      assertTrue(participant1.isPresent());
      assertEquals(user1Id, participant1.get().getUserId());
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the user doesn't have an associated room member then it"
            + " returns a status code 403")
    void getMeetingById_testUserIsNotRoomMember() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user2Id).owner(true),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response = dispatcher.get(url(meetingId), user1Token);

      assertEquals(403, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the meeting doesn't exist then it returns a status code"
            + " 404")
    void getMeetingById_testMeetingNotExists() throws Exception {
      MockHttpResponse response = dispatcher.get(url(UUID.randomUUID()), user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the user isn’t authenticated then it returns a status code"
            + " 401")
    void getMeetingById_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response = dispatcher.get(url(UUID.randomUUID()), null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }
  }

  @Nested
  @DisplayName("Delete meeting by id tests")
  class DeleteMeetingByIdTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s", meetingId);
    }

    @Test
    @DisplayName("Given a meeting identifier, correctly deletes the meeting and the participants")
    void deleteMeetingById_testOk() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveActiveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response = dispatcher.delete(url(meetingId), user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      assertTrue(meetingTestUtils.getMeetingById(meetingId).isEmpty());
      assertEquals(0, participantRepository.getByMeetingId(meetingId.toString()).size());
      verifyDeleteRoom(meetingId, VerificationTimes.once());
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the user doesn't have an associated room member then it"
            + " returns a status code 403")
    void deleteMeetingById_testUserIsNotRoomMember() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user2Id).owner(true),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response = dispatcher.delete(url(meetingId), user1Token);

      assertEquals(403, response.getStatus());
      assertEquals(0, response.getOutput().length);

      assertTrue(meetingTestUtils.getMeetingById(meetingId).isPresent());
      assertEquals(2, participantRepository.getByMeetingId(meetingId.toString()).size());
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the meeting doesn't exist then it returns a status code"
            + " 404")
    void deleteMeetingById_testMeetingNotExists() throws Exception {
      MockHttpResponse response = dispatcher.delete(url(UUID.randomUUID()), user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName(
        "Given a room identifier, if the user isn’t authenticated then it returns a status code"
            + " 401")
    void getMeetingById_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response = dispatcher.delete(url(UUID.randomUUID()), null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }
  }

  @Nested
  @DisplayName("Join permanent meeting Tests")
  class JoinPermanentMeetingTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/join", meetingId);
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, the authenticated user correctly joins to the meeting")
    void joinMeeting_testOk() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              MeetingType.PERMANENT,
              List.of(
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)),
              true);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), (String) null, Map.of("queue-id", user1Queue), user1Token);
      assertEquals(200, response.getStatus());
      assertEquals(
          "{\"status\":\"ACCEPTED\"}", new String(response.getOutput(), StandardCharsets.UTF_8));

      Meeting meeting = meetingTestUtils.getMeetingById(meetingId).orElseThrow();
      assertNotNull(meeting);
      assertEquals(meetingId.toString(), meeting.getId());
      assertEquals(room1Id.toString(), meeting.getRoomId());
      assertEquals(3, meeting.getParticipants().size());
      Participant newParticipant =
          meeting.getParticipants().stream()
              .filter(
                  participant ->
                      user1Id.toString().equals(participant.getUserId())
                          && user1Queue.equals(participant.getQueueId()))
              .findAny()
              .orElseThrow();
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, the authenticated user correctly re-joins to the meeting if he"
            + " is already in")
    void joinMeeting_testUpdateAlreadyJoined() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              MeetingType.PERMANENT,
              List.of(
                  ParticipantBuilder.create(user1Id, user2Queue),
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)),
              true);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), (String) null, Map.of("queue-id", user1Queue), user1Token);
      assertEquals(200, response.getStatus());
      assertEquals(
          "{\"status\":\"ACCEPTED\"}", new String(response.getOutput(), StandardCharsets.UTF_8));

      Meeting meeting = meetingTestUtils.getMeetingById(meetingId).orElseThrow();
      assertNotNull(meeting);
      assertEquals(meetingId.toString(), meeting.getId());
      assertEquals(room1Id.toString(), meeting.getRoomId());
      assertEquals(3, meeting.getParticipants().size());
      Participant newParticipant =
          meeting.getParticipants().stream()
              .filter(
                  participant ->
                      user1Id.toString().equals(participant.getUserId())
                          && user1Queue.equals(participant.getQueueId()))
              .findAny()
              .orElseThrow();
      verifyNoRemoveParticipant(meetingId, user1Id);
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the meeting is not active then it returns a status code"
            + " 424")
    void joinMeeting_testErrorMeetingNotActive() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              MeetingType.PERMANENT,
              List.of(ParticipantBuilder.create(user2Id, user2Queue)),
              false);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), (String) null, Map.of("queue-id", user1Queue), user1Token);

      assertEquals(424, response.getStatus());
      assertTrue(meetingTestUtils.getParticipant(meetingId, user1Id.toString()).isEmpty());
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the user doesn't have an associated room member then it"
            + " returns a status code 403")
    void joinMeeting_testUserIsNotRoomMember() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user2Id).owner(true),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), (String) null, Map.of("queue-id", user1Queue), user1Token);
      assertEquals(403, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the meeting doesn't exist then it returns a status code"
            + " 404")
    void joinMeeting_testMeetingNotExists() throws Exception {
      MockHttpResponse response =
          dispatcher.post(
              url(UUID.randomUUID()), (String) null, Map.of("queue-id", user1Queue), user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the user isn’t authenticated then it returns a status code"
            + " 401")
    void joinMeeting_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response =
          dispatcher.post(
              url(UUID.randomUUID()), (String) null, Map.of("queue-id", user1Queue), null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }
  }

  @Nested
  @DisplayName("Join scheduled meeting Tests")
  class JoinScheduledMeetingTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/join", meetingId);
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, the authenticated moderator correctly joins to the meeting")
    void joinMeeting_moderatorTestOk() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.TEMPORARY)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));

      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id, MeetingType.SCHEDULED, Collections.emptyList(), true);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), (String) null, Map.of("queue-id", user1Queue), user1Token);
      assertEquals(200, response.getStatus());
      assertEquals(
          "{\"status\":\"ACCEPTED\"}", new String(response.getOutput(), StandardCharsets.UTF_8));

      Meeting meeting = meetingTestUtils.getMeetingById(meetingId).orElseThrow();
      assertNotNull(meeting);
      assertEquals(meetingId.toString(), meeting.getId());
      assertEquals(room1Id.toString(), meeting.getRoomId());
      assertEquals(1, meeting.getParticipants().size());
      Participant newParticipant =
          meeting.getParticipants().stream()
              .filter(
                  participant ->
                      user1Id.toString().equals(participant.getUserId())
                          && user1Queue.equals(participant.getQueueId()))
              .findAny()
              .orElseThrow();
    }
  }

  @Nested
  @DisplayName("Leave meeting tests")
  class LeaveMeetingTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/leave", meetingId);
    }

    @Test
    @DisplayName("Given a meeting identifier, the authenticated user correctly leaves the meeting")
    void leaveMeeting_testOk() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveActiveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), (String) null, Map.of("queue-id", user2Queue), user2Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Meeting meeting = meetingTestUtils.getMeetingById(meetingId).orElseThrow();
      assertTrue(
          meeting.getParticipants().stream()
              .filter(
                  participant ->
                      user2Id.toString().equals(participant.getUserId())
                          && user2Queue.equals(participant.getQueueId()))
              .findAny()
              .isEmpty());
      verifyRemoveParticipant(meetingId, user2Id);
    }

    @Test
    @DisplayName(
        "If the videoserver rejects the removal, the user still leaves the meeting and the error is"
            + " only logged")
    void leaveMeeting_testOkVideoServerRejection() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveActiveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue)));
      videoServerMockServer.mockRoomServiceError(
          VideoServerMockServer.REMOVE_PARTICIPANT, 401, "unauthenticated");

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), (String) null, Map.of("queue-id", user2Queue), user2Token);

      assertEquals(204, response.getStatus());
      assertTrue(
          meetingTestUtils.getMeetingById(meetingId).orElseThrow().getParticipants().stream()
              .noneMatch(participant -> user2Id.toString().equals(participant.getUserId())));
      verifyRemoveParticipant(meetingId, user2Id);
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, the authenticated user correctly leaves the meeting as last"
            + " participant and the meeting is stopped")
    void leaveMeeting_testOkLastParticipant() throws Exception {
      Room room =
          integrationTestUtils.generateAndSaveRoom(
              Room.create()
                  .id(room1Id.toString())
                  .type(RoomTypeDto.GROUP)
                  .name("name")
                  .description("description"),
              List.of(
                  RoomMemberField.create().id(user1Id).owner(true),
                  RoomMemberField.create().id(user2Id),
                  RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              MeetingType.PERMANENT,
              List.of(ParticipantBuilder.create(user1Id, user1Queue)),
              true);
      integrationTestUtils.updateRoom(room.meetingId(meetingId.toString()));

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), (String) null, Map.of("queue-id", user1Queue), user1Token);

      Optional<Meeting> meetingById = meetingTestUtils.getMeetingById(meetingId);
      assertTrue(meetingById.isPresent());
      assertFalse(meetingById.get().getActive());

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("Given a meeting identifier, the authenticated user correctly leaves the meeting")
    void leaveMeeting_testOkModeratorOfTemporaryRoom() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.TEMPORARY)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), (String) null, Map.of("queue-id", user1Queue), user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Meeting meeting = meetingTestUtils.getMeetingById(meetingId).orElseThrow();
      assertTrue(
          meeting.getParticipants().stream()
              .filter(
                  participant ->
                      user1Id.toString().equals(participant.getUserId())
                          && user1Queue.equals(participant.getQueueId()))
              .findAny()
              .isEmpty());
      Optional<Room> room = integrationTestUtils.getRoomById(room1Id);
      assertTrue(room.isPresent());
      assertTrue(
          room.get().getSubscriptions().stream()
              .anyMatch(subscription -> user1Id.toString().equals(subscription.getUserId())));
    }

    @Test
    @DisplayName("Given a meeting identifier, the authenticated user correctly leaves the meeting")
    void leaveMeeting_testOkNonModeratorOfTemporaryRoom() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.TEMPORARY)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), (String) null, Map.of("queue-id", user2Queue), user2Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Meeting meeting = meetingTestUtils.getMeetingById(meetingId).orElseThrow();
      assertTrue(
          meeting.getParticipants().stream()
              .filter(
                  participant ->
                      user2Id.toString().equals(participant.getUserId())
                          && user2Queue.equals(participant.getQueueId()))
              .findAny()
              .isEmpty());
      Optional<Room> room = integrationTestUtils.getRoomById(room1Id);
      assertTrue(room.isPresent());
      assertTrue(
          room.get().getSubscriptions().stream()
              .anyMatch(subscription -> user2Id.toString().equals(subscription.getUserId())));
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the authenticated user isn't a meeting participant then it"
            + " returns 200")
    void leaveMeeting_testIsNotMeetingParticipant() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), (String) null, Map.of("queue-id", user1Queue), user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the meeting doesn't exist then it returns a status code"
            + " 404")
    void leaveMeeting_testMeetingNotExists() throws Exception {
      MockHttpResponse response =
          dispatcher.post(
              url(UUID.randomUUID()), (String) null, Map.of("queue-id", user1Queue), user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName(
        "Given a meeting identifier, if the user isn’t authenticated then it returns a status code"
            + " 401")
    void leaveMeeting_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response =
          dispatcher.post(
              url(UUID.randomUUID()), (String) null, Map.of("queue-id", user1Queue), null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }
  }

  @Nested
  @DisplayName("Kick meeting participant tests")
  class KickMeetingParticipantTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/kick", meetingId);
    }

    private String body(UUID userId) throws Exception {
      return objectMapper.writeValueAsString(KickParticipantDto.create().userToModerate(userId));
    }

    private UUID generateMeeting(boolean user2IsOwner) {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id).owner(user2IsOwner),
              RoomMemberField.create().id(user3Id)));
      return meetingTestUtils.generateAndSaveActiveMeeting(
          room1Id,
          List.of(
              ParticipantBuilder.create(user1Id, user1Queue),
              ParticipantBuilder.create(user2Id, user2Queue),
              ParticipantBuilder.create(user3Id, user3Queue)));
    }

    private boolean isUser2Participant(UUID meetingId) {
      return meetingTestUtils.getMeetingById(meetingId).orElseThrow().getParticipants().stream()
          .anyMatch(participant -> user2Id.toString().equals(participant.getUserId()));
    }

    @Test
    @DisplayName("Given a meeting and a participant, the moderator correctly kicks the participant")
    void kickMeetingParticipant_testOk() throws Exception {
      UUID meetingId = generateMeeting(false);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), body(user2Id), Map.of("queue-id", user1Queue), user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      assertFalse(isUser2Participant(meetingId));
      verifyRemoveParticipant(meetingId, user2Id);
    }

    @Test
    @DisplayName("Given a meeting and a moderator participant, a moderator correctly kicks it")
    void kickMeetingParticipant_testOkKickModerator() throws Exception {
      UUID meetingId = generateMeeting(true);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), body(user2Id), Map.of("queue-id", user1Queue), user1Token);

      assertEquals(204, response.getStatus());
      assertFalse(isUser2Participant(meetingId));
      assertTrue(
          integrationTestUtils.getRoomById(room1Id).orElseThrow().getSubscriptions().stream()
              .anyMatch(subscription -> user2Id.toString().equals(subscription.getUserId())));
    }

    @Test
    @DisplayName("If the authenticated user isn't a moderator then it returns a status code 403")
    void kickMeetingParticipant_testErrorUserIsNotAModerator() throws Exception {
      UUID meetingId = generateMeeting(false);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), body(user1Id), Map.of("queue-id", user2Queue), user2Token);

      assertEquals(403, response.getStatus());
      assertEquals(
          3, meetingTestUtils.getMeetingById(meetingId).orElseThrow().getParticipants().size());
    }

    @Test
    @DisplayName("If the authenticated user is a guest then it returns a status code 403")
    void kickMeetingParticipant_testErrorUserIsGuest() throws Exception {
      UUID meetingId = generateMeeting(false);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId),
              body(user2Id),
              Map.of("queue-id", UUID.randomUUID().toString()),
              MockedAccount.getGuestAccounts().get(0).getToken());

      assertEquals(403, response.getStatus());
      assertTrue(isUser2Participant(meetingId));
    }

    @Test
    @DisplayName("If the moderator tries to kick itself then it returns a status code 400")
    void kickMeetingParticipant_testErrorKickItself() throws Exception {
      UUID meetingId = generateMeeting(false);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), body(user1Id), Map.of("queue-id", user1Queue), user1Token);

      assertEquals(400, response.getStatus());
    }

    @Test
    @DisplayName("If the meeting is a one-to-one then it returns a status code 400")
    void kickMeetingParticipant_testErrorOneToOneMeeting() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create().id(room1Id.toString()).type(RoomTypeDto.ONE_TO_ONE),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue)));

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), body(user2Id), Map.of("queue-id", user1Queue), user1Token);

      assertEquals(400, response.getStatus());
      assertTrue(isUser2Participant(meetingId));
    }

    @Test
    @DisplayName("If the moderator isn't a meeting participant then it returns a status code 404")
    void kickMeetingParticipant_testErrorModeratorIsNotMeetingParticipant() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user2Id, user2Queue),
                  ParticipantBuilder.create(user3Id, user3Queue)));

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), body(user2Id), Map.of("queue-id", user1Queue), user1Token);

      assertEquals(404, response.getStatus());
      assertTrue(isUser2Participant(meetingId));
    }

    @Test
    @DisplayName(
        "If the user to kick isn't a meeting participant then it returns a status code 404")
    void kickMeetingParticipant_testErrorIsNotMeetingParticipant() throws Exception {
      UUID meetingId = generateMeeting(false);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId), body(UUID.randomUUID()), Map.of("queue-id", user1Queue), user1Token);

      assertEquals(404, response.getStatus());
    }

    @Test
    @DisplayName("If the user to kick is missing from the body then it returns a status code 400")
    void kickMeetingParticipant_testErrorMissingUserToModerate() throws Exception {
      UUID meetingId = generateMeeting(false);

      MockHttpResponse response =
          dispatcher.post(url(meetingId), "{}", Map.of("queue-id", user1Queue), user1Token);

      assertEquals(400, response.getStatus());
      assertEquals(
          3, meetingTestUtils.getMeetingById(meetingId).orElseThrow().getParticipants().size());
    }

    @Test
    @DisplayName("If the meeting doesn't exist then it returns a status code 404")
    void kickMeetingParticipant_testMeetingNotExists() throws Exception {
      MockHttpResponse response =
          dispatcher.post(
              url(UUID.randomUUID()), body(user2Id), Map.of("queue-id", user1Queue), user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("If the user isn’t authenticated then it returns a status code 401")
    void kickMeetingParticipant_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response =
          dispatcher.post(
              url(UUID.randomUUID()), body(user2Id), Map.of("queue-id", user1Queue), null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }
  }

  @Nested
  @DisplayName("Moderator mute tests")
  class ModeratorMuteTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/audio", meetingId);
    }

    private UUID meetingOfUser1AndUser2() {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id)));
      return meetingTestUtils.generateAndSaveActiveMeeting(
          room1Id,
          List.of(
              ParticipantBuilder.create(user1Id, user1Queue),
              ParticipantBuilder.create(user2Id, user2Queue)));
    }

    private MockHttpResponse mute(UUID meetingId, AudioStreamSettingsDto settings, String token)
        throws Exception {
      return dispatcher.put(
          url(meetingId), objectMapper.writeValueAsString(settings), Map.of(), token);
    }

    @Test
    @DisplayName(
        "A moderator mutes another participant's microphone, then the videoserver tells that"
            + " participant alone who did it")
    void moderatorMute_testOk() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();
      videoServerMockServer.mockParticipantMicrophone(user2Id.toString(), "TR_mic", false);

      MockHttpResponse response =
          mute(
              meetingId,
              AudioStreamSettingsDto.create().enabled(false).userToModerate(user2Id.toString()),
              user1Token);

      assertEquals(204, response.getStatus());
      verifyRoomService(
          VideoServerMockServer.MUTE_PUBLISHED_TRACK,
          String.format(
              "{\"room\":\"%s\",\"identity\":\"%s\",\"track_sid\":\"TR_mic\",\"muted\":true}",
              MeetingTestUtils.sessionRoomOf(meetingId), user2Id),
          VerificationTimes.once());
      HttpRequest[] sent =
          videoServerMockServer.retrieveRoomServiceRequests(VideoServerMockServer.SEND_DATA);
      assertEquals(1, sent.length);
      JsonNode packet = objectMapper.readTree(sent[0].getBodyAsString());
      assertEquals(MeetingTestUtils.sessionRoomOf(meetingId), packet.get("room").asText());
      assertEquals("RELIABLE", packet.get("kind").asText());
      assertEquals("carbonio.moderation", packet.get("topic").asText());
      assertEquals(
          List.of(user2Id.toString()),
          objectMapper.convertValue(packet.get("destination_identities"), List.class));
      assertEquals(
          objectMapper.readTree(
              String.format("{\"type\":\"microphoneMuted\",\"moderatorId\":\"%s\"}", user1Id)),
          objectMapper.readTree(Base64.getDecoder().decode(packet.get("data").asText())));
    }

    @Test
    @DisplayName("A participant whose microphone is already muted gets no mute and no notice")
    void moderatorMute_testOkMicrophoneAlreadyMuted() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();
      videoServerMockServer.mockParticipantMicrophone(user2Id.toString(), "TR_mic", true);

      MockHttpResponse response =
          mute(
              meetingId,
              AudioStreamSettingsDto.create().enabled(false).userToModerate(user2Id.toString()),
              user1Token);

      assertEquals(204, response.getStatus());
      verifyNoRoomService(VideoServerMockServer.MUTE_PUBLISHED_TRACK);
      verifyNoRoomService(VideoServerMockServer.SEND_DATA);
    }

    @Test
    @DisplayName("A participant not connected to the videoserver gets no mute and no notice")
    void moderatorMute_testOkParticipantNotInTheVideoServerRoom() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();

      MockHttpResponse response =
          mute(
              meetingId,
              AudioStreamSettingsDto.create().enabled(false).userToModerate(user2Id.toString()),
              user1Token);

      assertEquals(204, response.getStatus());
      verifyNoRoomService(VideoServerMockServer.MUTE_PUBLISHED_TRACK);
      verifyNoRoomService(VideoServerMockServer.SEND_DATA);
    }

    @Test
    @DisplayName("Enabling another participant's audio returns a status code 400")
    void moderatorMute_testErrorEnable() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();

      assertEquals(
          400,
          mute(
                  meetingId,
                  AudioStreamSettingsDto.create().enabled(true).userToModerate(user2Id.toString()),
                  user1Token)
              .getStatus());
      verifyNoRoomService(VideoServerMockServer.GET_PARTICIPANT);
    }

    @Test
    @DisplayName("Changing one's own audio returns a status code 400")
    void moderatorMute_testErrorOwnAudio() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();

      assertEquals(
          400,
          mute(meetingId, AudioStreamSettingsDto.create().enabled(false), user2Token).getStatus());
      assertEquals(
          400,
          mute(
                  meetingId,
                  AudioStreamSettingsDto.create().enabled(false).userToModerate(user1Id.toString()),
                  user1Token)
              .getStatus());
      verifyNoRoomService(VideoServerMockServer.GET_PARTICIPANT);
    }

    @Test
    @DisplayName("If the current user is not a moderator, it returns a status code 403")
    void moderatorMute_testErrorCurrentUserNotRoomOwner() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();

      MockHttpResponse response =
          mute(
              meetingId,
              AudioStreamSettingsDto.create().enabled(false).userToModerate(user1Id.toString()),
              user2Token);

      assertEquals(403, response.getStatus());
      verifyNoRoomService(VideoServerMockServer.MUTE_PUBLISHED_TRACK);
    }

    @Test
    @DisplayName("If the participant to mute isn't in the meeting, it returns a status code 404")
    void moderatorMute_testErrorUserNotMeetingParticipant() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();

      MockHttpResponse response =
          mute(
              meetingId,
              AudioStreamSettingsDto.create().enabled(false).userToModerate(user3Id.toString()),
              user1Token);

      assertEquals(404, response.getStatus());
    }

    @Test
    @DisplayName("If the meeting doesn't exist, it returns a status code 404")
    void moderatorMute_testErrorMeetingNotExists() throws Exception {
      MockHttpResponse response =
          mute(
              UUID.randomUUID(),
              AudioStreamSettingsDto.create().enabled(false).userToModerate(user2Id.toString()),
              user1Token);

      assertEquals(404, response.getStatus());
    }

    @Test
    @DisplayName("If the user isn’t authenticated, it returns a status code 401")
    void moderatorMute_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response =
          mute(
              UUID.randomUUID(),
              AudioStreamSettingsDto.create().enabled(false).userToModerate(user2Id.toString()),
              null);

      assertEquals(401, response.getStatus());
    }
  }

  @Nested
  @DisplayName("Hand tests")
  class HandTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/hand", meetingId);
    }

    private UUID meetingOfUser1AndUser2() {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id)));
      return meetingTestUtils.generateAndSaveActiveMeeting(
          room1Id,
          List.of(
              ParticipantBuilder.create(user1Id, user1Queue),
              ParticipantBuilder.create(user2Id, user2Queue)));
    }

    private MockHttpResponse hand(UUID meetingId, HandStatusDto status, String token)
        throws Exception {
      return dispatcher.put(
          url(meetingId), objectMapper.writeValueAsString(status), Map.of(), token);
    }

    private JsonNode onlyUpdate() throws Exception {
      HttpRequest[] updates =
          videoServerMockServer.retrieveRoomServiceRequests(
              VideoServerMockServer.UPDATE_PARTICIPANT);
      assertEquals(1, updates.length);
      return objectMapper.readTree(updates[0].getBodyAsString());
    }

    @Test
    @DisplayName(
        "A participant raises their hand: the videoserver attribute carries the WSC time, and"
            + " nothing else changes")
    void raiseHand_testOk() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();
      videoServerMockServer.mockConnectedParticipant(user2Id.toString(), "{}");

      MockHttpResponse response = hand(meetingId, HandStatusDto.create().raised(true), user2Token);

      assertEquals(204, response.getStatus());
      JsonNode update = onlyUpdate();
      assertEquals(MeetingTestUtils.sessionRoomOf(meetingId), update.get("room").asText());
      assertEquals(user2Id.toString(), update.get("identity").asText());
      assertEquals(List.of("attributes", "identity", "room"), sortedFields(update));
      assertTrue(
          update
              .path("attributes")
              .path("hand_raised_at")
              .asText()
              .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z"));
    }

    private JsonNode onlyNotice() throws Exception {
      HttpRequest[] notices =
          videoServerMockServer.retrieveRoomServiceRequests(VideoServerMockServer.SEND_DATA);
      assertEquals(1, notices.length);
      return objectMapper.readTree(notices[0].getBodyAsString());
    }

    private List<String> sortedFields(JsonNode node) {
      List<String> fields = new ArrayList<>();
      node.fieldNames().forEachRemaining(fields::add);
      return fields.stream().sorted().toList();
    }

    @Test
    @DisplayName("A participant lowers their hand: the videoserver attribute is deleted")
    void lowerHand_testOk() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();
      videoServerMockServer.mockConnectedParticipant(
          user2Id.toString(), "{\"hand_raised_at\":\"2026-12-14T10:00:00.000Z\"}");

      MockHttpResponse response = hand(meetingId, HandStatusDto.create().raised(false), user2Token);

      assertEquals(204, response.getStatus());
      assertEquals(
          objectMapper.readTree("{\"hand_raised_at\":\"\"}"), onlyUpdate().get("attributes"));
      verifyNoRoomService(VideoServerMockServer.SEND_DATA);
    }

    @Test
    @DisplayName("A raised hand raised again keeps its time")
    void raiseHand_testOkAlreadyRaised() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();
      videoServerMockServer.mockConnectedParticipant(
          user2Id.toString(), "{\"hand_raised_at\":\"2026-12-14T10:00:00.000Z\"}");

      MockHttpResponse response = hand(meetingId, HandStatusDto.create().raised(true), user2Token);

      assertEquals(204, response.getStatus());
      verifyNoRoomService(VideoServerMockServer.UPDATE_PARTICIPANT);
    }

    @Test
    @DisplayName(
        "A moderator lowers another participant's hand, then the videoserver tells that"
            + " participant alone who did it")
    void lowerHand_testOkModerator() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();
      videoServerMockServer.mockConnectedParticipant(
          user2Id.toString(), "{\"hand_raised_at\":\"2026-12-14T10:00:00.000Z\"}");

      MockHttpResponse response =
          hand(
              meetingId,
              HandStatusDto.create().raised(false).userToModerate(user2Id.toString()),
              user1Token);

      assertEquals(204, response.getStatus());
      JsonNode update = onlyUpdate();
      assertEquals(user2Id.toString(), update.get("identity").asText());
      assertEquals(objectMapper.readTree("{\"hand_raised_at\":\"\"}"), update.get("attributes"));
      JsonNode notice = onlyNotice();
      assertEquals(MeetingTestUtils.sessionRoomOf(meetingId), notice.get("room").asText());
      assertEquals("RELIABLE", notice.get("kind").asText());
      assertEquals("carbonio.moderation", notice.get("topic").asText());
      assertEquals(
          List.of(user2Id.toString()),
          objectMapper.convertValue(notice.get("destination_identities"), List.class));
      assertEquals(
          objectMapper.readTree(
              String.format("{\"type\":\"handLowered\",\"moderatorId\":\"%s\"}", user1Id)),
          objectMapper.readTree(Base64.getDecoder().decode(notice.get("data").asText())));
    }

    @Test
    @DisplayName(
        "If the participant is not connected to the videoserver, it returns a status code 424")
    void raiseHand_testErrorNotConnectedToTheVideoServer() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();

      MockHttpResponse response = hand(meetingId, HandStatusDto.create().raised(true), user2Token);

      assertEquals(424, response.getStatus());
      verifyNoRoomService(VideoServerMockServer.UPDATE_PARTICIPANT);
    }

    @Test
    @DisplayName("Raising another participant's hand returns a status code 400")
    void raiseHand_testErrorForAnotherUser() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();

      MockHttpResponse response =
          hand(
              meetingId,
              HandStatusDto.create().raised(true).userToModerate(user2Id.toString()),
              user1Token);

      assertEquals(400, response.getStatus());
      verifyNoRoomService(VideoServerMockServer.UPDATE_PARTICIPANT);
    }

    @Test
    @DisplayName(
        "If a non-moderator lowers another participant's hand, it returns a status code 403")
    void lowerHand_testErrorNotAModerator() throws Exception {
      UUID meetingId = meetingOfUser1AndUser2();

      MockHttpResponse response =
          hand(
              meetingId,
              HandStatusDto.create().raised(false).userToModerate(user1Id.toString()),
              user2Token);

      assertEquals(403, response.getStatus());
      verifyNoRoomService(VideoServerMockServer.UPDATE_PARTICIPANT);
    }

    @Test
    @DisplayName("If the user isn't a meeting participant, it returns a status code 404")
    void raiseHand_testErrorUserNotMeetingParticipant() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id, List.of(ParticipantBuilder.create(user1Id, user1Queue)));

      MockHttpResponse response = hand(meetingId, HandStatusDto.create().raised(true), user2Token);

      assertEquals(404, response.getStatus());
    }

    @Test
    @DisplayName("If the user isn’t authenticated, it returns a status code 401")
    void raiseHand_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response =
          hand(UUID.randomUUID(), HandStatusDto.create().raised(true), null);

      assertEquals(401, response.getStatus());
    }
  }

  @Nested
  @DisplayName("Media connection tests")
  class MediaConnectionTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/media/connection", meetingId);
    }

    private UUID generateMeeting(boolean active, boolean user1IsParticipant) {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id)));
      List<ParticipantBuilder> participants =
          user1IsParticipant
              ? List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue))
              : List.of(ParticipantBuilder.create(user2Id, user2Queue));
      return meetingTestUtils.generateAndSaveMeeting(
          room1Id, MeetingType.PERMANENT, participants, active);
    }

    private JsonNode tokenPayload(String token) throws Exception {
      String[] segments = token.split("\\.");
      assertEquals(3, segments.length);
      return objectMapper.readTree(Base64.getUrlDecoder().decode(segments[1]));
    }

    private void verifyCreateRoom(UUID meetingId, VerificationTimes times) {
      verifyRoomService(
          VideoServerMockServer.CREATE_ROOM,
          String.format("{\"name\":\"%s\"}", MeetingTestUtils.sessionRoomOf(meetingId)),
          times);
    }

    @Test
    @DisplayName(
        "Given an active meeting, the participant gets the signalling path and a token bound to"
            + " the user and the meeting")
    void getMediaConnection_testOk() throws Exception {
      UUID meetingId = generateMeeting(true, true);

      MockHttpResponse response = dispatcher.get(url(meetingId), user1Token);

      assertEquals(200, response.getStatus());
      JsonNode connection = objectMapper.readTree(response.getContentAsString());
      assertEquals("/services/videoserver", connection.get("path").asText());
      JsonNode payload = tokenPayload(connection.get("token").asText());
      assertEquals(user1Id.toString(), payload.get("sub").asText());
      assertEquals(
          MeetingTestUtils.sessionRoomOf(meetingId), payload.get("video").get("room").asText());
      assertTrue(payload.get("video").get("roomJoin").asBoolean());
      verifyCreateRoom(meetingId, VerificationTimes.once());
    }

    @Test
    @DisplayName("Every connection request ensures the videoserver room exists")
    void getMediaConnection_testOkCreatesRoomOnEveryRequest() throws Exception {
      UUID meetingId = generateMeeting(true, true);

      assertEquals(200, dispatcher.get(url(meetingId), user1Token).getStatus());
      assertEquals(200, dispatcher.get(url(meetingId), user1Token).getStatus());

      verifyCreateRoom(meetingId, VerificationTimes.exactly(2));
    }

    @Test
    @DisplayName("If the user isn't authenticated, it returns a status code 401")
    void getMediaConnection_testErrorUnauthenticatedUser() throws Exception {
      UUID meetingId = generateMeeting(true, true);

      MockHttpResponse response = dispatcher.get(url(meetingId), null);

      assertEquals(401, response.getStatus());
      verifyCreateRoom(meetingId, VerificationTimes.exactly(0));
    }

    @Test
    @DisplayName("If no videoserver is available, it returns a status code 424")
    void getMediaConnection_testErrorVideoServerNotAvailable() throws Exception {
      UUID meetingId = generateMeeting(true, true);
      meetingTestUtils.closeVideoServerAvailability();

      MockHttpResponse response = dispatcher.get(url(meetingId), user1Token);

      assertEquals(424, response.getStatus());
      verifyCreateRoom(meetingId, VerificationTimes.exactly(0));
    }

    @Test
    @DisplayName(
        "The videoserver availability is checked before the meeting, so an unknown meeting returns"
            + " a status code 424 when no videoserver is available")
    void getMediaConnection_testErrorVideoServerNotAvailableBeforeMeetingLookup() throws Exception {
      meetingTestUtils.closeVideoServerAvailability();

      MockHttpResponse response = dispatcher.get(url(UUID.randomUUID()), user1Token);

      assertEquals(424, response.getStatus());
    }

    @Test
    @DisplayName("If the meeting doesn't exist, it returns a status code 404")
    void getMediaConnection_testErrorMeetingNotExists() throws Exception {
      MockHttpResponse response = dispatcher.get(url(UUID.randomUUID()), user1Token);

      assertEquals(404, response.getStatus());
    }

    @Test
    @DisplayName("If the user isn't a meeting participant, it returns a status code 404")
    void getMediaConnection_testErrorUserIsNotMeetingParticipant() throws Exception {
      UUID meetingId = generateMeeting(true, false);

      MockHttpResponse response = dispatcher.get(url(meetingId), user1Token);

      assertEquals(404, response.getStatus());
      verifyCreateRoom(meetingId, VerificationTimes.exactly(0));
    }

    @Test
    @DisplayName("If the meeting isn't active, it returns a status code 400")
    void getMediaConnection_testErrorMeetingNotActive() throws Exception {
      UUID meetingId = generateMeeting(false, true);

      MockHttpResponse response = dispatcher.get(url(meetingId), user1Token);

      assertEquals(400, response.getStatus());
      verifyCreateRoom(meetingId, VerificationTimes.exactly(0));
    }

    @Test
    @DisplayName("If the videoserver rejects the room creation, it returns a status code 424")
    void getMediaConnection_testErrorRoomCreationRejected() throws Exception {
      UUID meetingId = generateMeeting(true, true);
      videoServerMockServer.mockRoomServiceError(
          VideoServerMockServer.CREATE_ROOM, 500, "internal");

      MockHttpResponse response = dispatcher.get(url(meetingId), user1Token);

      assertEquals(424, response.getStatus());
    }

    @Test
    @DisplayName("If the videoserver is unreachable during the room creation, it returns 424")
    void getMediaConnection_testErrorRoomCreationUnreachable() throws Exception {
      UUID meetingId = generateMeeting(true, true);
      videoServerMockServer.mockRoomServiceError(
          VideoServerMockServer.CREATE_ROOM, 503, "unavailable");

      MockHttpResponse response = dispatcher.get(url(meetingId), user1Token);

      assertEquals(424, response.getStatus());
    }
  }

  @Nested
  @DisplayName("Media diagnostics tests")
  class MediaDiagnosticsTests {

    private static Instant fixedTime = Instant.now();
    private ListAppender<ILoggingEvent> logs;

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/media/diagnostics", meetingId);
    }

    @BeforeEach
    void nextHourAndCaptureLogs() {
      fixedTime = fixedTime.plus(Duration.ofHours(1));
      ((AppClock) clock).fixTimeAt(fixedTime);
      logs = new ListAppender<>();
      logs.start();
      ((Logger) LoggerFactory.getLogger(ChatsLogger.class)).addAppender(logs);
    }

    @AfterEach
    void releaseTimeAndLogs() {
      ((Logger) LoggerFactory.getLogger(ChatsLogger.class)).detachAppender(logs);
      ((AppClock) clock).removeFixTime();
    }

    private UUID generateMeeting() {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id),
              RoomMemberField.create().id(user3Id)));
      return meetingTestUtils.generateAndSaveActiveMeeting(
          room1Id,
          List.of(
              ParticipantBuilder.create(user1Id, user1Queue),
              ParticipantBuilder.create(user2Id, user2Queue)));
    }

    private static String events(int count) {
      StringBuilder body = new StringBuilder("{\"events\":[");
      for (int i = 0; i < count; i++) {
        body.append(i == 0 ? "" : ",")
            .append("{\"ts\":")
            .append(1765789200000L + i)
            .append(",\"kind\":\"tick\",\"data\":{\"n\":")
            .append(i)
            .append("}}");
      }
      return body.append("]}").toString();
    }

    private MockHttpResponse send(UUID meetingId, String body, String token) throws Exception {
      return dispatcher.post(url(meetingId), body, token);
    }

    private List<String> loggedLines(UUID meetingId) {
      return logs.list.stream()
          .map(ILoggingEvent::getFormattedMessage)
          .filter(line -> line.startsWith("media-diag meeting=" + meetingId + " "))
          .toList();
    }

    @Test
    @DisplayName("A participant's events are logged one line each, and nothing comes back")
    void sendMediaDiagnostics_testOk() throws Exception {
      UUID meetingId = generateMeeting();

      MockHttpResponse response =
          send(
              meetingId,
              "{\"events\":[{\"ts\":1765789200000,\"kind\":\"disconnected\",\"data\":"
                  + "{\"reason\":\"SIGNAL_CLOSE\",\"attempt\":2}},"
                  + "{\"ts\":1765789200500,\"kind\":\"reconnected\"}]}",
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      assertEquals(
          List.of(
              "media-diag meeting="
                  + meetingId
                  + " user="
                  + user1Id
                  + " ts=1765789200000 kind=disconnected"
                  + " data={\"reason\":\"SIGNAL_CLOSE\",\"attempt\":2}",
              "media-diag meeting="
                  + meetingId
                  + " user="
                  + user1Id
                  + " ts=1765789200500 kind=reconnected data={}"),
          loggedLines(meetingId));
    }

    @Test
    @DisplayName("A participant who left is accepted for ten minutes, then not found")
    void sendMediaDiagnostics_testOkRecentlyLeftParticipant() throws Exception {
      UUID meetingId = generateMeeting();
      assertEquals(
          204,
          dispatcher
              .post(
                  String.format("/meetings/%s/leave", meetingId),
                  (String) null,
                  Map.of("queue-id", user2Queue),
                  user2Token)
              .getStatus());

      assertEquals(204, send(meetingId, events(1), user2Token).getStatus());

      ((AppClock) clock).fixTimeAt(fixedTime.plus(ParticipantServiceImpl.RECENT_PARTICIPANT_TIME));
      assertEquals(404, send(meetingId, events(1), user2Token).getStatus());
      assertEquals(1, loggedLines(meetingId).size());
    }

    @Test
    @DisplayName("A room member who is not a participant gets 404, nothing is logged")
    void sendMediaDiagnostics_testErrorNotAParticipant() throws Exception {
      UUID meetingId = generateMeeting();

      assertEquals(
          404,
          send(
                  meetingId,
                  events(1),
                  MockedAccount.getAccount(MockedAccountType.LUCY_VAN_PELT).getToken())
              .getStatus());
      assertTrue(loggedLines(meetingId).isEmpty());
    }

    @Test
    @DisplayName("A meeting that does not exist gets 404")
    void sendMediaDiagnostics_testErrorMeetingNotExists() throws Exception {
      assertEquals(404, send(UUID.randomUUID(), events(1), user1Token).getStatus());
    }

    @Test
    @DisplayName("Without authentication it is 401")
    void sendMediaDiagnostics_testErrorUnauthenticated() throws Exception {
      UUID meetingId = generateMeeting();

      assertEquals(401, send(meetingId, events(1), null).getStatus());
      assertTrue(loggedLines(meetingId).isEmpty());
    }

    @Test
    @DisplayName("A body over 64 KiB is 413, nothing is logged")
    void sendMediaDiagnostics_testErrorBodyTooLarge() throws Exception {
      UUID meetingId = generateMeeting();
      String padding = "x".repeat(64 * 1024);
      String body =
          "{\"events\":[{\"ts\":1,\"kind\":\"big\",\"data\":{\"p\":\"" + padding + "\"}}]}";

      assertEquals(413, send(meetingId, body, user1Token).getStatus());
      assertTrue(loggedLines(meetingId).isEmpty());
      assertEquals(204, send(meetingId, events(1), user1Token).getStatus());
    }

    @Test
    @DisplayName("More than 200 events are 413, 200 are accepted")
    void sendMediaDiagnostics_testErrorTooManyEvents() throws Exception {
      UUID meetingId = generateMeeting();

      assertEquals(413, send(meetingId, events(201), user1Token).getStatus());
      assertTrue(loggedLines(meetingId).isEmpty());
      assertEquals(204, send(meetingId, events(200), user1Token).getStatus());
      assertEquals(200, loggedLines(meetingId).size());
    }

    @Test
    @DisplayName("A second call within a second is 429, one a second later is accepted")
    void sendMediaDiagnostics_testErrorTooManyRequests() throws Exception {
      UUID meetingId = generateMeeting();

      assertEquals(204, send(meetingId, events(1), user1Token).getStatus());
      assertEquals(429, send(meetingId, events(1), user1Token).getStatus());
      assertEquals(204, send(meetingId, events(1), user2Token).getStatus());
      ((AppClock) clock).fixTimeAt(fixedTime.plusSeconds(1));
      assertEquals(204, send(meetingId, events(1), user1Token).getStatus());
      assertEquals(3, loggedLines(meetingId).size());
    }

    record MalformedBody(String problem, String body) {

      @Override
      public String toString() {
        return problem;
      }
    }

    static Stream<MalformedBody> malformedBodies() {
      return Stream.of(
          new MalformedBody("not JSON", "not json"),
          new MalformedBody("no events", "{}"),
          new MalformedBody("no event in the list", "{\"events\":[]}"),
          new MalformedBody("events not a list", "{\"events\":\"x\"}"),
          new MalformedBody("no time", "{\"events\":[{\"kind\":\"noTime\"}]}"),
          new MalformedBody("no kind", "{\"events\":[{\"ts\":1}]}"),
          new MalformedBody("empty kind", "{\"events\":[{\"ts\":1,\"kind\":\"\"}]}"),
          new MalformedBody(
              "kind over 64 characters",
              "{\"events\":[{\"ts\":1,\"kind\":\"" + "k".repeat(65) + "\"}]}"),
          new MalformedBody(
              "data not an object", "{\"events\":[{\"ts\":1,\"kind\":\"k\",\"data\":\"text\"}]}"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedBodies")
    @DisplayName("A malformed body is 400, nothing is logged")
    void sendMediaDiagnostics_testErrorMalformed(MalformedBody malformed) throws Exception {
      UUID meetingId = generateMeeting();

      assertEquals(400, send(meetingId, malformed.body(), user1Token).getStatus());
      assertTrue(loggedLines(meetingId).isEmpty());
    }
  }
}
