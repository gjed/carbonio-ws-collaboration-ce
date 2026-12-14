// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.web.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zextras.carbonio.chats.core.data.entity.Room;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.web.api.VideoServerWebhookApi;
import com.zextras.carbonio.chats.it.annotations.ApiIntegrationTest;
import com.zextras.carbonio.chats.it.entity.ParticipantBuilder;
import com.zextras.carbonio.chats.it.extensions.VideoServerExtension;
import com.zextras.carbonio.chats.it.tools.ResteasyRequestDispatcher;
import com.zextras.carbonio.chats.it.tools.VideoServerMockServer;
import com.zextras.carbonio.chats.it.utils.IntegrationTestUtils;
import com.zextras.carbonio.chats.it.utils.IntegrationTestUtils.RoomMemberField;
import com.zextras.carbonio.chats.it.utils.MeetingTestUtils;
import com.zextras.carbonio.chats.it.utils.MockedAccount;
import com.zextras.carbonio.chats.it.utils.MockedAccount.MockedAccountType;
import com.zextras.carbonio.chats.model.RoomTypeDto;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jboss.resteasy.mock.MockHttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockserver.verify.VerificationTimes;

@ApiIntegrationTest
class VideoServerWebhookApiIT {

  private static final String URL = "/videoserver/webhooks";

  private final ResteasyRequestDispatcher dispatcher;
  private final MeetingTestUtils meetingTestUtils;
  private final IntegrationTestUtils integrationTestUtils;
  private final VideoServerMockServer videoServerMockServer;
  private final ObjectMapper objectMapper;
  private final Clock clock;

  private final UUID user1Id = MockedAccount.getAccount(MockedAccountType.SNOOPY).getUUID();
  private final UUID user2Id = MockedAccount.getAccount(MockedAccountType.CHARLIE_BROWN).getUUID();
  private final UUID roomId = UUID.fromString("7b0c2a51-31f5-4c1e-9a7e-3f1f0a2b4c5d");
  private UUID meetingId;

  public VideoServerWebhookApiIT(
      VideoServerWebhookApi videoServerWebhookApi,
      ResteasyRequestDispatcher dispatcher,
      MeetingTestUtils meetingTestUtils,
      IntegrationTestUtils integrationTestUtils,
      VideoServerMockServer videoServerMockServer,
      ObjectMapper objectMapper,
      Clock clock) {
    this.dispatcher = dispatcher;
    this.meetingTestUtils = meetingTestUtils;
    this.integrationTestUtils = integrationTestUtils;
    this.videoServerMockServer = videoServerMockServer;
    this.objectMapper = objectMapper;
    this.clock = clock;
    this.dispatcher.getRegistry().addSingletonResource(videoServerWebhookApi);
  }

  @BeforeEach
  void activeMeetingWithTwoParticipants() {
    integrationTestUtils.generateAndSaveRoom(
        Room.create().id(roomId.toString()).type(RoomTypeDto.GROUP).name("room").description("d"),
        List.of(
            RoomMemberField.create().id(user1Id).owner(true),
            RoomMemberField.create().id(user2Id)));
    meetingId =
        meetingTestUtils.generateAndSaveMeeting(
            roomId,
            MeetingType.PERMANENT,
            List.of(
                ParticipantBuilder.create(user1Id, UUID.randomUUID().toString()),
                ParticipantBuilder.create(user2Id, UUID.randomUUID().toString())),
            true);
  }

  private String participantLeft(String room, UUID identity, long joinedAtMs) {
    return "{\"event\":\"participant_left\",\"room\":{\"sid\":\"RM_1\",\"name\":\""
        + room
        + "\"},\"participant\":{\"sid\":\"PA_left\",\"identity\":\""
        + identity
        + "\",\"state\":\"DISCONNECTED\",\"joinedAt\":\""
        + joinedAtMs / 1000
        + "\",\"joinedAtMs\":\""
        + joinedAtMs
        + "\"},\"id\":\"EV_1\",\"createdAt\":\""
        + clock.millis() / 1000
        + "\"}";
  }

  private MockHttpResponse post(byte[] body, Map<String, String> headers) throws Exception {
    return dispatcher.post(URL, body, headers, null);
  }

  private MockHttpResponse postSigned(String body) throws Exception {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    return post(
        bytes, Map.of("Authorization", token(VideoServerExtension.API_SECRET, sha256(bytes))));
  }

  private boolean isParticipant(UUID userId) {
    return meetingTestUtils.getParticipant(meetingId, userId.toString()).isPresent();
  }

  @Test
  @DisplayName("A signed participant_left of a connection opened after the join removes them")
  void participantLeft_removesTheParticipant() throws Exception {
    MockHttpResponse response =
        postSigned(
            participantLeft(
                MeetingTestUtils.sessionRoomOf(meetingId), user2Id, clock.millis() + 60_000));

    assertEquals(200, response.getStatus());
    assertFalse(isParticipant(user2Id));
    assertTrue(isParticipant(user1Id));
    videoServerMockServer.verify(
        videoServerMockServer.roomServiceRequest(
            VideoServerMockServer.REMOVE_PARTICIPANT,
            String.format(
                "{\"room\":\"%s\",\"identity\":\"%s\",\"revoke_token_ts\":\"${json-unit.any-number}\"}",
                MeetingTestUtils.sessionRoomOf(meetingId), user2Id)),
        VerificationTimes.once());
  }

  @Test
  @DisplayName("The last participant leaving the videoserver room stops the meeting")
  void participantLeft_ofTheLastParticipant_stopsTheMeeting() throws Exception {
    String room = MeetingTestUtils.sessionRoomOf(meetingId);

    postSigned(participantLeft(room, user2Id, clock.millis() + 60_000));
    postSigned(participantLeft(room, user1Id, clock.millis() + 60_000));

    assertFalse(meetingTestUtils.getMeetingById(meetingId).orElseThrow().getActive());
    videoServerMockServer.verify(
        videoServerMockServer.roomServiceRequest(
            VideoServerMockServer.DELETE_ROOM, String.format("{\"room\":\"%s\"}", room)),
        VerificationTimes.once());
  }

  @Test
  @DisplayName("A connection opened before the participant joined again does not remove them")
  void participantLeft_ofAConnectionOlderThanTheJoin_keepsTheParticipant() throws Exception {
    MockHttpResponse response =
        postSigned(
            participantLeft(
                MeetingTestUtils.sessionRoomOf(meetingId), user2Id, clock.millis() - 3_600_000));

    assertEquals(200, response.getStatus());
    assertTrue(isParticipant(user2Id));
  }

  @Test
  @DisplayName("An identity connected again to the room is kept")
  void participantLeft_identityConnectedAgain_keepsTheParticipant() throws Exception {
    videoServerMockServer.mockRoomService(
        VideoServerMockServer.GET_PARTICIPANT,
        200,
        "{\"sid\":\"PA_new\",\"identity\":\"" + user2Id + "\",\"state\":\"ACTIVE\"}");

    MockHttpResponse response =
        postSigned(
            participantLeft(
                MeetingTestUtils.sessionRoomOf(meetingId), user2Id, clock.millis() + 60_000));

    assertEquals(200, response.getStatus());
    assertTrue(isParticipant(user2Id));
  }

  @Test
  @DisplayName("Events of an unknown or old room are ignored")
  void participantLeft_ofAnUnknownRoom_isIgnored() throws Exception {
    MockHttpResponse response =
        postSigned(participantLeft(meetingId.toString(), user2Id, clock.millis() + 60_000));

    assertEquals(200, response.getStatus());
    assertTrue(isParticipant(user2Id));
    videoServerMockServer.verify(
        videoServerMockServer.roomServiceRequest(VideoServerMockServer.GET_PARTICIPANT),
        VerificationTimes.exactly(0));
  }

  @Test
  @DisplayName("A webhook without the Authorization header is rejected")
  void missingAuthorization_isRejected() throws Exception {
    MockHttpResponse response =
        post(
            participantLeft(
                    MeetingTestUtils.sessionRoomOf(meetingId), user2Id, clock.millis() + 60_000)
                .getBytes(StandardCharsets.UTF_8),
            Map.of());

    assertEquals(401, response.getStatus());
    assertTrue(isParticipant(user2Id));
  }

  @Test
  @DisplayName("A webhook signed with another secret is rejected")
  void badSignature_isRejected() throws Exception {
    byte[] body =
        participantLeft(MeetingTestUtils.sessionRoomOf(meetingId), user2Id, clock.millis() + 60_000)
            .getBytes(StandardCharsets.UTF_8);

    MockHttpResponse response =
        post(
            body,
            Map.of(
                "Authorization", token("another-secret-of-the-same-length-000000", sha256(body))));

    assertEquals(401, response.getStatus());
    assertTrue(isParticipant(user2Id));
  }

  @Test
  @DisplayName("A webhook whose body is not the signed one is rejected")
  void bodyNotMatchingItsChecksum_isRejected() throws Exception {
    String room = MeetingTestUtils.sessionRoomOf(meetingId);
    byte[] signed =
        participantLeft(room, user1Id, clock.millis() + 60_000).getBytes(StandardCharsets.UTF_8);
    byte[] sent =
        participantLeft(room, user2Id, clock.millis() + 60_000).getBytes(StandardCharsets.UTF_8);

    MockHttpResponse response =
        post(sent, Map.of("Authorization", token(VideoServerExtension.API_SECRET, sha256(signed))));

    assertEquals(401, response.getStatus());
    assertTrue(isParticipant(user1Id));
    assertTrue(isParticipant(user2Id));
  }

  private static String sha256(byte[] body) throws Exception {
    return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(body));
  }

  private String token(String secret, String sha256) throws Exception {
    long now = clock.millis() / 1000;
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", VideoServerExtension.API_KEY);
    claims.put("nbf", now);
    claims.put("exp", now + 300);
    claims.put("sha256", sha256);
    Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
    String unsigned =
        encoder.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes())
            + "."
            + encoder.encodeToString(objectMapper.writeValueAsBytes(claims));
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return unsigned + "." + encoder.encodeToString(mac.doFinal(unsigned.getBytes()));
  }
}
