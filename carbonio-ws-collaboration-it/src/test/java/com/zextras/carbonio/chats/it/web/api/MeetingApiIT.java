// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.web.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zextras.carbonio.chats.api.MeetingsApi;
import com.zextras.carbonio.chats.core.data.entity.*;
import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.data.entity.Room;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.repository.ParticipantRepository;
import com.zextras.carbonio.chats.it.annotations.ApiIntegrationTest;
import com.zextras.carbonio.chats.it.entity.ParticipantBuilder;
import com.zextras.carbonio.chats.it.tools.DrainableDeferredVideoServerCalls;
import com.zextras.carbonio.chats.it.tools.ResteasyRequestDispatcher;
import com.zextras.carbonio.chats.it.tools.VideoServerMockServer;
import com.zextras.carbonio.chats.it.utils.IntegrationTestUtils;
import com.zextras.carbonio.chats.it.utils.IntegrationTestUtils.RoomMemberField;
import com.zextras.carbonio.chats.it.utils.MeetingTestUtils;
import com.zextras.carbonio.chats.it.utils.MockedAccount;
import com.zextras.carbonio.chats.it.utils.MockedAccount.MockedAccountType;
import com.zextras.carbonio.chats.model.AudioStreamSettingsDto;
import com.zextras.carbonio.chats.model.HandStatusDto;
import com.zextras.carbonio.chats.model.JoinSettingsDto;
import com.zextras.carbonio.chats.model.KickParticipantDto;
import com.zextras.carbonio.chats.model.MediaStreamSettingsDto;
import com.zextras.carbonio.chats.model.MediaStreamSettingsDto.TypeEnum;
import com.zextras.carbonio.chats.model.MeetingDto;
import com.zextras.carbonio.chats.model.MeetingTypeDto;
import com.zextras.carbonio.chats.model.NewMeetingDataDto;
import com.zextras.carbonio.chats.model.ParticipantDto;
import com.zextras.carbonio.chats.model.RoomTypeDto;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jboss.resteasy.mock.MockHttpResponse;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockserver.model.HttpRequest;
import org.mockserver.verify.VerificationTimes;

@ApiIntegrationTest
class MeetingApiIT {

  private final ResteasyRequestDispatcher dispatcher;
  private final ParticipantRepository participantRepository;
  private final MeetingTestUtils meetingTestUtils;
  private final ObjectMapper objectMapper;
  private final IntegrationTestUtils integrationTestUtils;
  private final VideoServerMockServer videoServerMockServer;
  private final DrainableDeferredVideoServerCalls deferredVideoServerCalls;
  private final Clock clock;

  public MeetingApiIT(
      MeetingsApi meetingsApi,
      ResteasyRequestDispatcher dispatcher,
      ParticipantRepository participantRepository,
      MeetingTestUtils meetingTestUtils,
      ObjectMapper objectMapper,
      IntegrationTestUtils integrationTestUtils,
      VideoServerMockServer videoServerMockServer,
      DrainableDeferredVideoServerCalls deferredVideoServerCalls,
      Clock clock) {
    this.dispatcher = dispatcher;
    this.participantRepository = participantRepository;
    this.meetingTestUtils = meetingTestUtils;
    this.objectMapper = objectMapper;
    this.integrationTestUtils = integrationTestUtils;
    this.videoServerMockServer = videoServerMockServer;
    this.deferredVideoServerCalls = deferredVideoServerCalls;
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
            meetingId, userId),
        VerificationTimes.once());
  }

  private void verifyNoRemoveParticipant(UUID meetingId, UUID userId) {
    verifyRoomService(
        VideoServerMockServer.REMOVE_PARTICIPANT,
        String.format("{\"room\":\"%s\",\"identity\":\"%s\"}", meetingId, userId),
        VerificationTimes.exactly(0));
  }

  private void verifyDeleteRoom(UUID meetingId, VerificationTimes times) {
    verifyRoomService(
        VideoServerMockServer.DELETE_ROOM, String.format("{\"room\":\"%s\"}", meetingId), times);
  }

  private List<Long> revokeTokenTimestamps(UUID meetingId) throws Exception {
    List<Long> timestamps = new ArrayList<>();
    for (HttpRequest request :
        videoServerMockServer.retrieveRoomServiceRequests(
            VideoServerMockServer.REMOVE_PARTICIPANT)) {
      JsonNode body = objectMapper.readTree(request.getBodyAsString());
      if (meetingId.toString().equals(body.get("room").asText())) {
        timestamps.add(body.get("revoke_token_ts").asLong());
      }
    }
    return timestamps;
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
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));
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
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

      MockHttpResponse response = dispatcher.post(url(meeting1Id), user1Token);

      assertEquals(200, response.getStatus());
      MeetingDto meeting =
          objectMapper.readValue(response.getContentAsString(), new TypeReference<>() {});
      assertEquals(meeting1Id, meeting.getId());
      assertEquals(true, meeting.isActive());
      verifyRoomService(
          VideoServerMockServer.CREATE_ROOM,
          String.format("{\"name\":\"%s\"}", meeting1Id),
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
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)),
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
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)),
              true);
      Instant stoppedAt = clock.instant();
      MockHttpResponse response = dispatcher.post(url(meeting1Id), user1Token);
      assertEquals(200, response.getStatus());
      verifyDeleteRoom(meeting1Id, VerificationTimes.exactly(0));
      verifyNoRoomService(VideoServerMockServer.REMOVE_PARTICIPANT);
      MeetingDto meeting =
          objectMapper.readValue(response.getContentAsString(), new TypeReference<>() {});
      assertEquals(meeting1Id, meeting.getId());
      assertEquals(false, meeting.isActive());
      assertEquals(0, meeting.getParticipants().size());
      deferredVideoServerCalls.awaitIdle();
      verifyDeleteRoom(meeting1Id, VerificationTimes.once());
      verifyRemoveParticipant(meeting1Id, user1Id);
      verifyRemoveParticipant(meeting1Id, user2Id);
      verifyRemoveParticipant(meeting1Id, user3Id);
      videoServerMockServer.verify(
          videoServerMockServer.roomServiceRequest(VideoServerMockServer.DELETE_ROOM),
          videoServerMockServer.roomServiceRequest(VideoServerMockServer.REMOVE_PARTICIPANT));
      assertTrue(
          revokeTokenTimestamps(meeting1Id).stream()
              .allMatch(ts -> ts > stoppedAt.getEpochSecond()));
    }

    @Test
    @DisplayName("A meeting restarted before its room is deleted keeps the room")
    void stopMeeting_testOkRestartedWithinTheGraceKeepsItsRoom() throws Exception {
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
          dispatcher
              .post(String.format("/meetings/%s/start", meeting1Id), user1Token)
              .getStatus());
      deferredVideoServerCalls.awaitIdle();

      assertTrue(meetingTestUtils.getMeetingById(meeting1Id).orElseThrow().getActive());
      verifyRoomService(
          VideoServerMockServer.CREATE_ROOM,
          String.format("{\"name\":\"%s\"}", meeting1Id),
          VerificationTimes.once());
      verifyDeleteRoom(meeting1Id, VerificationTimes.exactly(0));
    }

    @Test
    @DisplayName(
        "A participant who joins the restarted meeting within the grace keeps the videoserver"
            + " connection, the other participants of the stopped meeting are removed with their"
            + " tokens")
    void stopMeeting_testOkRestartedWithinTheGraceRemovesWhoDidNotJoinAgain() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("room1")
              .description("Room one"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id)));
      UUID meeting1Id =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              MeetingType.PERMANENT,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue)),
              true);

      assertEquals(200, dispatcher.post(url(meeting1Id), user1Token).getStatus());
      assertEquals(
          200,
          dispatcher.post(String.format("/meetings/%s/start", meeting1Id), user1Token).getStatus());
      assertEquals(
          200,
          dispatcher
              .post(
                  String.format("/meetings/%s/join", meeting1Id),
                  objectMapper.writeValueAsString(
                      JoinSettingsDto.create().audioStreamEnabled(false).videoStreamEnabled(false)),
                  Map.of("queue-id", user2Queue),
                  user2Token)
              .getStatus());
      deferredVideoServerCalls.awaitIdle();

      verifyDeleteRoom(meeting1Id, VerificationTimes.exactly(0));
      verifyNoRemoveParticipant(meeting1Id, user2Id);
      verifyRemoveParticipant(meeting1Id, user1Id);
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
      deferredVideoServerCalls.awaitIdle();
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
      deferredVideoServerCalls.awaitIdle();
      verifyDeleteRoom(meeting1Id, VerificationTimes.once());
    }

    @Test
    @DisplayName(
        "If the videoserver rejects the room deletion, the meeting is stopped anyway: the deletion"
            + " runs after the response and its failure is only logged")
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
      deferredVideoServerCalls.awaitIdle();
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
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));
      UUID meeting2Id =
          meetingTestUtils.generateAndSaveMeeting(
              room2Id,
              List.of(
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(false),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true)));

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
      assertTrue(participant.get().isVideoStreamEnabled());
      assertTrue(participant.get().isAudioStreamEnabled());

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
      assertFalse(participant.get().isVideoStreamEnabled());
      assertTrue(participant.get().isAudioStreamEnabled());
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
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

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
      assertTrue(participant1.get().isVideoStreamEnabled());
      assertTrue(participant1.get().isAudioStreamEnabled());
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
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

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
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));


      MockHttpResponse response = dispatcher.delete(url(meetingId), user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      assertTrue(meetingTestUtils.getMeetingById(meetingId).isEmpty());
      assertEquals(0, participantRepository.getByMeetingId(meetingId.toString()).size());
      deferredVideoServerCalls.awaitIdle();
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
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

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
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)),
              true);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId),
              objectMapper.writeValueAsString(
                  JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);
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
      assertFalse(newParticipant.hasAudioStreamOn());
      assertFalse(newParticipant.hasVideoStreamOn());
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
                  ParticipantBuilder.create(user1Id, user2Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(false),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)),
              true);

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId),
              objectMapper.writeValueAsString(
                  JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);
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
      assertFalse(newParticipant.hasAudioStreamOn());
      assertFalse(newParticipant.hasVideoStreamOn());
      deferredVideoServerCalls.awaitIdle();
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
              url(meetingId),
              objectMapper.writeValueAsString(
                  JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(424, response.getStatus());
      assertTrue(
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).isEmpty());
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
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

      MockHttpResponse response =
          dispatcher.post(
              url(meetingId),
              objectMapper.writeValueAsString(
                  JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);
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
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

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
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false)),
              Map.of("queue-id", user1Queue),
              null);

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
              url(meetingId),
              objectMapper.writeValueAsString(
                  JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);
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
      assertFalse(newParticipant.hasAudioStreamOn());
      assertFalse(newParticipant.hasVideoStreamOn());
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
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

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
          meetingTestUtils.generateAndSaveMeeting(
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
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true)),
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
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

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
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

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
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user3Id, user3Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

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
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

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
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  JoinSettingsDto.create().audioStreamEnabled(true).videoStreamEnabled(false)),
              Map.of("queue-id", user1Queue),
              null);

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
      return meetingTestUtils.generateAndSaveMeeting(
          room1Id,
          List.of(
              ParticipantBuilder.create(user1Id, user1Queue)
                  .audioStreamOn(true)
                  .videoStreamOn(true),
              ParticipantBuilder.create(user2Id, user2Queue)
                  .audioStreamOn(false)
                  .videoStreamOn(true),
              ParticipantBuilder.create(user3Id, user3Queue)
                  .audioStreamOn(false)
                  .videoStreamOn(false)));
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
      verifyNoRemoveParticipant(meetingId, user2Id);
      assertEquals(0, response.getOutput().length);
      assertFalse(isUser2Participant(meetingId));
      deferredVideoServerCalls.awaitIdle();
      verifyRemoveParticipant(meetingId, user2Id);
    }

    @Test
    @DisplayName(
        "A kicked participant who joins again before the removal keeps the new videoserver"
            + " connection")
    void kickMeetingParticipant_testOkRejoinWithinTheGrace() throws Exception {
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
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue)),
              true);

      assertEquals(
          204,
          dispatcher
              .post(url(meetingId), body(user2Id), Map.of("queue-id", user1Queue), user1Token)
              .getStatus());
      assertEquals(
          200,
          dispatcher
              .post(
                  String.format("/meetings/%s/join", meetingId),
                  objectMapper.writeValueAsString(
                      JoinSettingsDto.create().audioStreamEnabled(false).videoStreamEnabled(false)),
                  Map.of("queue-id", user2Queue),
                  user2Token)
              .getStatus());
      deferredVideoServerCalls.awaitIdle();

      assertTrue(isUser2Participant(meetingId));
      verifyNoRemoveParticipant(meetingId, user2Id);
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
  @DisplayName("Enable video stream tests")
  class EnableVideoStreamTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/media", meetingId);
    }

    @Test
    @DisplayName(
        "Video stream correctly enabled for the current session and it returns a status code 204")
    void enableVideoStream_testOkEnableWithSessionEqualToCurrent() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertTrue(participant.hasVideoStreamOn());
    }

    @Test
    @DisplayName(
        "If video stream is already enabled for the current session, correctly it ignores and"
            + " returns a status code 204")
    void enableVideoStream_testOkVideoStreamAlreadyEnabledWithSessionEqualToCurrent()
        throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertTrue(participant.hasVideoStreamOn());
    }

    @Test
    @DisplayName(
        "If the requested session isn't in the meeting participants, it returns a status code 404")
    void enableVideoStream_testErrorSessionNotFoundInMeetingParticipants() throws Exception {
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
              List.of(
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it returns a status code 404")
    void enableVideoStream_testErrorMeetingNotExists() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);
      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("If sdp is not present then it enables the stream and returns a status code 204")
    void enableVideoStream_testOkSdpNotPresent() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(false)
                      .screenStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertTrue(participant.hasVideoStreamOn());
    }

    @Test
    @DisplayName("If the user isn’t authenticated then it returns a status code 401")
    void enableVideoStream_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(true)),
              Map.of(),
              null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }
  }

  @Nested
  @DisplayName("Disable video stream tests")
  class DisableVideoStreamTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/media", meetingId);
    }

    @Test
    @DisplayName(
        "It disables the video stream for the current session and returns a status code 204")
    void disableVideoStream_testOkDisableWithSessionEqualToCurrent() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertFalse(participant.hasVideoStreamOn());
    }

    @Test
    @DisplayName(
        "If video stream is already disabled for the current session, correctly it ignores and"
            + " returns a status code 204")
    void disableVideoStream_testOkVideoStreamAlreadyDisabledWithSessionEqualToCurrent()
        throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertFalse(participant.hasVideoStreamOn());
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it returns a status code 404")
    void disableVideoStream_testErrorMeetingNotExists() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("If the user isn’t authenticated, it returns a status code 401")
    void disableVideoStream_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.VIDEO).enabled(false)),
              Map.of(),
              null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }
  }

  @Nested
  @DisplayName("Enable audio stream tests")
  class EnableAudioStreamTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/audio", meetingId);
    }

    @Test
    @DisplayName(
        "Audio stream correctly enabled for the current user and it returns a status code 204")
    void enableAudioStream_testOkEnableWithSessionEqualToCurrent() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(true)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(AudioStreamSettingsDto.create().enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertTrue(participant.hasAudioStreamOn());
    }

    @Test
    @DisplayName(
        "If audio stream is already enabled for the current session, correctly it ignores and"
            + " returns a status code 204")
    void enableAudioStream_testOkAudioStreamAlreadyEnabledWithSessionEqualToCurrent()
        throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(AudioStreamSettingsDto.create().enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertTrue(participant.hasAudioStreamOn());
    }

    @Test
    @DisplayName(
        "If the requested session isn't in the meeting participants, it returns a status code 404")
    void enableAudioStream_testErrorSessionNotFoundInMeetingParticipants() throws Exception {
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
              List.of(
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(AudioStreamSettingsDto.create().enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it returns a status code 404")
    void enableAudioStream_testErrorMeetingNotExists() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(AudioStreamSettingsDto.create().enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);
      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("If the user isn’t authenticated then it returns a status code 401")
    void enableAudioStream_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(AudioStreamSettingsDto.create().enabled(true)),
              Map.of(),
              null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }
  }

  @Nested
  @DisplayName("Disable audio stream tests")
  class DisableAudioStreamTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/audio", meetingId);
    }

    @Test
    @DisplayName("It disables the audio stream for the current user and returns a status code 204")
    void disableAudioStream_testOkDisableWithSessionEqualToCurrent() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(AudioStreamSettingsDto.create().enabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertFalse(participant.hasAudioStreamOn());
      verifyNoRoomService(VideoServerMockServer.GET_PARTICIPANT);
      verifyNoRoomService(VideoServerMockServer.MUTE_PUBLISHED_TRACK);
    }

    @Test
    @DisplayName(
        "If audio stream is already disabled for the current user, correctly it ignores and returns"
            + " a status code 204")
    void disableAudioStream_testOkAudioStreamAlreadyDisabledWithSessionEqualToCurrent()
        throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(AudioStreamSettingsDto.create().enabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertFalse(participant.hasAudioStreamOn());
    }

    @Test
    @DisplayName("It disables the audio stream for another user and returns a status code 204")
    void disableAudioStream_testOkDisableWithAnotherSession() throws Exception {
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
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(false)));
      videoServerMockServer.mockParticipantMicrophone(user2Id.toString(), "TR_mic", false);

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  AudioStreamSettingsDto.create()
                      .enabled(false)
                      .userToModerate(user2Id.toString())),
              Map.of("queue-id", user1Queue),
              user1Token);
      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user2Id.toString()).orElseThrow();
      assertFalse(participant.hasAudioStreamOn());
      verifyRoomService(
          VideoServerMockServer.GET_PARTICIPANT,
          String.format("{\"room\":\"%s\",\"identity\":\"%s\"}", meetingId, user2Id),
          VerificationTimes.once());
      verifyRoomService(
          VideoServerMockServer.MUTE_PUBLISHED_TRACK,
          String.format(
              "{\"room\":\"%s\",\"identity\":\"%s\",\"track_sid\":\"TR_mic\",\"muted\":true}",
              meetingId, user2Id),
          VerificationTimes.once());
    }

    @Test
    @DisplayName(
        "If the moderated user has no unmuted microphone track, it updates the flag without muting"
            + " any track")
    void disableAudioStream_testOkModeratedUserMicrophoneAlreadyMuted() throws Exception {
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
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(false)));
      videoServerMockServer.mockParticipantMicrophone(user2Id.toString(), "TR_mic", true);

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  AudioStreamSettingsDto.create()
                      .enabled(false)
                      .userToModerate(user2Id.toString())),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertFalse(
          meetingTestUtils
              .getParticipant(meetingId, user2Id.toString())
              .orElseThrow()
              .hasAudioStreamOn());
      verifyRoomService(
          VideoServerMockServer.GET_PARTICIPANT,
          String.format("{\"room\":\"%s\",\"identity\":\"%s\"}", meetingId, user2Id),
          VerificationTimes.once());
      verifyNoRoomService(VideoServerMockServer.MUTE_PUBLISHED_TRACK);
    }

    @Test
    @DisplayName(
        "If the moderated user is not in the videoserver room, it updates the flag without muting"
            + " any track")
    void disableAudioStream_testOkModeratedUserNotInVideoServerRoom() throws Exception {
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
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  AudioStreamSettingsDto.create()
                      .enabled(false)
                      .userToModerate(user2Id.toString())),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertFalse(
          meetingTestUtils
              .getParticipant(meetingId, user2Id.toString())
              .orElseThrow()
              .hasAudioStreamOn());
      verifyNoRoomService(VideoServerMockServer.MUTE_PUBLISHED_TRACK);
    }

    @Test
    @DisplayName(
        "If audio stream is already disabled for another session, correctly it ignores and it"
            + " returns a status code 204")
    void disableAudioStream_testOkAudioStreamAlreadyDisabledWithAnotherSession() throws Exception {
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
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));
      videoServerMockServer.mockParticipantMicrophone(user2Id.toString(), "TR_mic", false);

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  AudioStreamSettingsDto.create()
                      .enabled(false)
                      .userToModerate(user2Id.toString())),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user2Id.toString()).orElseThrow();
      assertFalse(participant.hasAudioStreamOn());
      verifyRoomService(
          VideoServerMockServer.MUTE_PUBLISHED_TRACK,
          "{\"track_sid\":\"TR_mic\",\"muted\":true}",
          VerificationTimes.once());
    }

    @Test
    @DisplayName("If current user isn't a room owner, it returns a status code 403")
    void disableAudioStream_testErrorCurrentUserNotRoomOwner() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id),
              RoomMemberField.create().id(user2Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .videoStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  AudioStreamSettingsDto.create()
                      .enabled(false)
                      .userToModerate(user2Id.toString())),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(403, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName(
        "If the requested session isn't in the meeting participants, it returns a status code 404")
    void disableAudioStream_testErrorSessionNotFoundInMeetingParticipants() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(true)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  AudioStreamSettingsDto.create()
                      .enabled(false)
                      .userToModerate(user2Id.toString())),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it returns a status code 404")
    void disableAudioStream_testErrorMeetingNotExists() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(AudioStreamSettingsDto.create().enabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("If the user isn’t authenticated, it returns a status code 401")
    void disableAudioStream_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(AudioStreamSettingsDto.create().enabled(false)),
              Map.of(),
              null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }
  }

  @Nested
  @DisplayName("Enable screen stream tests")
  class EnableScreenStreamTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/media", meetingId);
    }

    @Test
    @DisplayName(
        "Screen stream correctly enabled for the current session and it returns a status code 204")
    void enableScreenStream_testOkEnableWithSessionEqualToCurrent() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .screenStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertTrue(participant.hasScreenStreamOn());
    }

    @Test
    @DisplayName(
        "If screen stream is already enabled for the current session, correctly it ignores and"
            + " returns a status code 204")
    void enableScreenStream_testOkScreenStreamAlreadyEnabledWithSessionEqualToCurrent()
        throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .screenStreamOn(true)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertTrue(participant.hasScreenStreamOn());
    }

    @Test
    @DisplayName(
        "If the requested session isn't in the meeting participants, it returns a status code 404")
    void enableScreenStream_testErrorSessionNotFoundInMeetingParticipants() throws Exception {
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
              List.of(
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .audioStreamOn(false)
                      .screenStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it returns a status code 404")
    void enableScreenStream_testErrorMeetingNotExists() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);
      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("If sdp is not present then it enables the stream and returns a status code 204")
    void enableScreenStream_testOkSdpNotPresent() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .videoStreamOn(false)
                      .screenStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertTrue(participant.hasScreenStreamOn());
    }

    @Test
    @DisplayName("If the user isn’t authenticated then it returns a status code 401")
    void enableScreenStream_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(true)),
              Map.of(),
              null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }
  }

  @Nested
  @DisplayName("Disable screen stream tests")
  class DisableScreenStreamTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/media", meetingId);
    }

    @Test
    @DisplayName(
        "It disables the screen stream for the current session and returns a status code 204")
    void disableScreenStream_testOkDisableWithSessionEqualToCurrent() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .screenStreamOn(true)));
      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertFalse(participant.hasScreenStreamOn());
    }

    @Test
    @DisplayName(
        "If screen stream is already disabled for the current session, correctly it ignores and"
            + " returns a status code 204")
    void disableScreenStream_testOkScreenStreamAlreadyDisabledWithSessionEqualToCurrent()
        throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .audioStreamOn(true)
                      .screenStreamOn(false)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);
      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertFalse(participant.hasScreenStreamOn());
    }

    @Test
    @DisplayName("If the requested meeting doesn't exist, it returns a status code 404")
    void disableScreenStream_testErrorMeetingNotExists() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(404, response.getStatus());
      assertEquals(0, response.getOutput().length);
    }

    @Test
    @DisplayName("If the user isn’t authenticated, it returns a status code 401")
    void disableScreenStream_testErrorUnauthenticatedUser() throws Exception {
      MockHttpResponse response =
          dispatcher.put(
              url(UUID.randomUUID()),
              objectMapper.writeValueAsString(
                  MediaStreamSettingsDto.create().type(TypeEnum.SCREEN).enabled(false)),
              Map.of(),
              null);

      assertEquals(401, response.getStatus());
      assertEquals(0, response.getOutput().length);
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
          String.format("{\"name\":\"%s\"}", meetingId),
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
      assertEquals(meetingId.toString(), payload.get("video").get("room").asText());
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
    void getMediaConnection_testErrorVideoServerNotAvailableBeforeMeetingLookup()
        throws Exception {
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
  @DisplayName("Raise hand tests")
  class RaiseHandTests {

    private String url(UUID meetingId) {
      return String.format("/meetings/%s/hand", meetingId);
    }

    @Test
    @DisplayName(
        "It raises the hand for the current session in a meeting and returns a status code 204")
    void raiseHand_testOk() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id, List.of(ParticipantBuilder.create(user1Id, user1Queue)));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(HandStatusDto.create().raised(true)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);

      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertNotNull(participant.getHandRaisedAt());
    }

    @Test
    @DisplayName(
        "It stop raising the hand for the current session in a meeting and returns a status code"
            + " 204")
    void stopRaisingHand_testOk() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(RoomMemberField.create().id(user1Id).owner(true)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue)
                      .handRaisedAt(OffsetDateTime.parse("2025-04-04T15:34:17Z"))));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(HandStatusDto.create().raised(false)),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);

      Participant participant =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertNull(participant.getHandRaisedAt());
    }

    @Test
    @DisplayName(
        "If requester is a moderator it stop raising the hand for another session in a meeting and"
            + " returns a status code 204")
    void stopRaisingHand_testOkModerator() throws Exception {
      integrationTestUtils.generateAndSaveRoom(
          Room.create()
              .id(room1Id.toString())
              .type(RoomTypeDto.GROUP)
              .name("name")
              .description("description"),
          List.of(
              RoomMemberField.create().id(user1Id).owner(true),
              RoomMemberField.create().id(user2Id).owner(false)));
      UUID meetingId =
          meetingTestUtils.generateAndSaveMeeting(
              room1Id,
              List.of(
                  ParticipantBuilder.create(user1Id, user1Queue),
                  ParticipantBuilder.create(user2Id, user2Queue)
                      .handRaisedAt(OffsetDateTime.parse("2025-04-04T15:34:17Z"))));

      MockHttpResponse response =
          dispatcher.put(
              url(meetingId),
              objectMapper.writeValueAsString(
                  HandStatusDto.create().raised(false).userToModerate(user2Id.toString())),
              Map.of("queue-id", user1Queue),
              user1Token);

      assertEquals(204, response.getStatus());
      assertEquals(0, response.getOutput().length);

      Participant participantUser1 =
          meetingTestUtils.getParticipant(meetingId, user1Id.toString()).orElseThrow();
      assertNull(participantUser1.getHandRaisedAt());
      Participant participantUser2 =
          meetingTestUtils.getParticipant(meetingId, user2Id.toString()).orElseThrow();
      assertNull(participantUser2.getHandRaisedAt());
    }
  }
}
