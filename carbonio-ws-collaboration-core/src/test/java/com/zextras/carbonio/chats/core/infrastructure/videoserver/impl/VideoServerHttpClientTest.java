// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.exception.VideoServerUnreachableException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConfig;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerParticipant;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@UnitTest
class VideoServerHttpClientTest {

  private static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");
  private static final String ROOM = "3a7f5a0e-1a2b-4c3d-8e9f-001122334455";
  private static final String USER = "9b2e1f30-0000-4000-8000-000000000001";

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final VideoServerConfig config = mock(VideoServerConfig.class);
  private final List<Recorded> requests = new CopyOnWriteArrayList<>();
  private final Queue<Reply> replies = new ArrayDeque<>();
  private HttpServer server;
  private String baseUrl;

  private record Recorded(
      String method, String path, String query, String auth, String type, String body) {}

  private record Reply(int status, String contentType, String body) {}

  @BeforeEach
  void startServer() throws IOException {
    when(config.getApiKey()).thenReturn(Optional.of("test-key"));
    when(config.getApiSecret()).thenReturn(Optional.of("test-secret-that-is-only-a-fixture"));
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          requests.add(
              new Recorded(
                  exchange.getRequestMethod(),
                  exchange.getRequestURI().getPath(),
                  exchange.getRequestURI().getQuery(),
                  exchange.getRequestHeaders().getFirst("Authorization"),
                  exchange.getRequestHeaders().getFirst("Content-Type"),
                  new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
          Reply reply;
          synchronized (replies) {
            reply = replies.isEmpty() ? new Reply(200, "application/json", "{}") : replies.poll();
          }
          byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", reply.contentType());
          exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
          if (body.length > 0) exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  private void reply(int status, String body) {
    replies.add(new Reply(status, "application/json", body));
  }

  private void replyText(int status, String body) {
    replies.add(new Reply(status, "text/plain", body));
  }

  private VideoServerHttpClient client() {
    return client(baseUrl);
  }

  private VideoServerHttpClient client(String url) {
    return new VideoServerHttpClient(
        HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
        url,
        objectMapper,
        new LiveKitAccessTokens(config, objectMapper, Clock.fixed(NOW, ZoneOffset.UTC)));
  }

  private JsonNode body(Recorded request) throws IOException {
    return objectMapper.readTree(request.body());
  }

  private JsonNode claims(Recorded request) throws IOException {
    String token = request.auth().substring("Bearer ".length());
    return objectMapper.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
  }

  private Recorded only() {
    assertEquals(1, requests.size());
    return requests.getFirst();
  }

  @Nested
  class RequestShape {

    @Test
    void createRoom_postsTheRoomNameWithARoomCreateToken() throws IOException {
      client().createRoom(ROOM, null);

      Recorded request = only();
      assertEquals("POST", request.method());
      assertEquals("/twirp/livekit.RoomService/CreateRoom", request.path());
      assertEquals("application/json", request.type());
      assertEquals(Map.of("name", ROOM), objectMapper.convertValue(body(request), Map.class));
      JsonNode claims = claims(request);
      assertEquals("test-key", claims.get("iss").asText());
      assertFalse(claims.has("sub"));
      assertEquals(objectMapper.readTree("{\"roomCreate\":true}"), claims.get("video"));
      assertEquals(NOW.getEpochSecond() + 60, claims.get("exp").asLong());
    }

    @Test
    void createRoom_withMetadata_sendsIt() throws IOException {
      client().createRoom(ROOM, "{\"meetingId\":\"m\"}");

      assertEquals(
          Map.of("name", ROOM, "metadata", "{\"meetingId\":\"m\"}"),
          objectMapper.convertValue(body(only()), Map.class));
    }

    @Test
    void listParticipants_readsIdentitySidAndState_withARoomAdminToken() throws IOException {
      reply(
          200,
          "{\"participants\":[{\"sid\":\"PA_1\",\"identity\":\""
              + USER
              + "\",\"state\":\"ACTIVE\",\"tracks\":[]},"
              + "{\"sid\":\"PA_2\",\"identity\":\"carbonio-recorder\",\"state\":\"DISCONNECTED\"}]}");

      List<VideoServerParticipant> participants = client().listParticipants(ROOM);

      assertEquals(
          List.of(
              new VideoServerParticipant(USER, "PA_1", "ACTIVE", List.of(), Map.of()),
              new VideoServerParticipant(
                  "carbonio-recorder", "PA_2", "DISCONNECTED", List.of(), Map.of())),
          participants);
      Recorded request = only();
      assertEquals("/twirp/livekit.RoomService/ListParticipants", request.path());
      assertEquals(objectMapper.readTree("{\"room\":\"" + ROOM + "\"}"), body(request));
      assertEquals(
          objectMapper.readTree("{\"room\":\"" + ROOM + "\",\"roomAdmin\":true}"),
          claims(request).get("video"));
    }

    @Test
    void deleteRoom_postsTheRoomWithARoomCreateToken() throws IOException {
      assertTrue(client().deleteRoom(ROOM));

      Recorded request = only();
      assertEquals("/twirp/livekit.RoomService/DeleteRoom", request.path());
      assertEquals(Map.of("room", ROOM), objectMapper.convertValue(body(request), Map.class));
      assertEquals(objectMapper.readTree("{\"roomCreate\":true}"), claims(request).get("video"));
    }

    @Test
    void removeParticipant_revokesTokensIssuedBeforeTheGivenSecond_withARoomAdminToken()
        throws IOException {
      client().removeParticipant(ROOM, USER, NOW.plusMillis(900));

      Recorded request = only();
      assertEquals("/twirp/livekit.RoomService/RemoveParticipant", request.path());
      assertEquals(
          objectMapper.readTree(
              "{\"room\":\""
                  + ROOM
                  + "\",\"identity\":\""
                  + USER
                  + "\",\"revoke_token_ts\":"
                  + NOW.getEpochSecond()
                  + "}"),
          body(request));
      assertEquals(
          objectMapper.readTree("{\"room\":\"" + ROOM + "\",\"roomAdmin\":true}"),
          claims(request).get("video"));
    }

    @Test
    void removeParticipant_withoutACutoff_sendsNoRevocationTime() throws IOException {
      client().removeParticipant(ROOM, "carbonio-recorder", null);

      assertEquals(
          objectMapper.readTree("{\"room\":\"" + ROOM + "\",\"identity\":\"carbonio-recorder\"}"),
          body(only()));
    }

    @Test
    void getParticipant_readsItsTracks() throws IOException {
      reply(
          200,
          "{\"sid\":\"PA_1\",\"identity\":\""
              + USER
              + "\",\"state\":\"ACTIVE\",\"tracks\":["
              + "{\"sid\":\"TR_cam\",\"type\":\"VIDEO\",\"source\":\"CAMERA\",\"muted\":false},"
              + "{\"sid\":\"TR_mic\",\"type\":\"AUDIO\",\"source\":\"MICROPHONE\",\"muted\":false},"
              + "{\"sid\":\"TR_mic2\",\"type\":\"AUDIO\",\"source\":\"MICROPHONE\",\"muted\":true}],"
              + "\"joined_at\":\"1765447200\"}");

      VideoServerParticipant participant = client().getParticipant(ROOM, USER).orElseThrow();

      assertEquals(USER, participant.identity());
      assertEquals("PA_1", participant.sid());
      assertTrue(participant.isConnected());
      assertEquals(3, participant.tracks().size());
      assertEquals(
          List.of(new VideoServerParticipant.Track("TR_mic", "MICROPHONE", false)),
          participant.unmutedMicrophones());
      Recorded request = only();
      assertEquals("/twirp/livekit.RoomService/GetParticipant", request.path());
      assertEquals(
          objectMapper.readTree("{\"room\":\"" + ROOM + "\",\"identity\":\"" + USER + "\"}"),
          body(request));
      assertEquals(
          objectMapper.readTree("{\"room\":\"" + ROOM + "\",\"roomAdmin\":true}"),
          claims(request).get("video"));
    }

    @Test
    void mutePublishedTrack_mutesTheGivenTrack() throws IOException {
      client().mutePublishedTrack(ROOM, USER, "TR_mic");

      Recorded request = only();
      assertEquals("/twirp/livekit.RoomService/MutePublishedTrack", request.path());
      assertEquals(
          objectMapper.readTree(
              "{\"room\":\""
                  + ROOM
                  + "\",\"identity\":\""
                  + USER
                  + "\",\"track_sid\":\"TR_mic\",\"muted\":true}"),
          body(request));
    }

    @Test
    void getParticipant_readsItsAttributes() {
      reply(
          200,
          "{\"identity\":\""
              + USER
              + "\",\"tracks\":[],\"attributes\":{\"hand_raised_at\":\"2026-12-11T10:00:00.042Z\"}}");

      VideoServerParticipant participant = client().getParticipant(ROOM, USER).orElseThrow();

      assertEquals(Map.of("hand_raised_at", "2026-12-11T10:00:00.042Z"), participant.attributes());
    }

    @Test
    void getParticipant_withoutAttributes_hasNone() {
      reply(200, "{\"identity\":\"" + USER + "\",\"tracks\":[]}");

      assertEquals(Map.of(), client().getParticipant(ROOM, USER).orElseThrow().attributes());
    }

    @Test
    void updateParticipantAttributes_sendsTheAttributesOnly_withARoomAdminToken()
        throws IOException {
      reply(200, "{\"identity\":\"" + USER + "\"}");

      client()
          .updateParticipantAttributes(
              ROOM, USER, Map.of("hand_raised_at", "2026-12-11T10:00:00.042Z"));

      Recorded request = only();
      assertEquals("/twirp/livekit.RoomService/UpdateParticipant", request.path());
      assertEquals(
          objectMapper.readTree(
              "{\"room\":\""
                  + ROOM
                  + "\",\"identity\":\""
                  + USER
                  + "\",\"attributes\":{\"hand_raised_at\":\"2026-12-11T10:00:00.042Z\"}}"),
          body(request));
      assertFalse(body(request).has("permission"));
      assertEquals(
          objectMapper.readTree("{\"room\":\"" + ROOM + "\",\"roomAdmin\":true}"),
          claims(request).get("video"));
    }

    @Test
    void updateParticipantAttributes_withAnEmptyValue_sendsItToDeleteTheAttribute()
        throws IOException {
      client().updateParticipantAttributes(ROOM, USER, Map.of("hand_raised_at", ""));

      assertEquals("", body(only()).path("attributes").path("hand_raised_at").asText("missing"));
    }

    @Test
    void sendData_sendsAReliablePacketToTheGivenIdentities_withItsTopic() throws IOException {
      byte[] data = "{\"type\":\"microphoneMuted\"}".getBytes(StandardCharsets.UTF_8);

      client().sendData(ROOM, List.of(USER), "carbonio.moderation", data);

      Recorded request = only();
      assertEquals("/twirp/livekit.RoomService/SendData", request.path());
      assertEquals(
          objectMapper.readTree(
              "{\"room\":\""
                  + ROOM
                  + "\",\"data\":\""
                  + Base64.getEncoder().encodeToString(data)
                  + "\",\"kind\":\"RELIABLE\",\"destination_identities\":[\""
                  + USER
                  + "\"],\"topic\":\"carbonio.moderation\"}"),
          body(request));
      assertEquals(
          objectMapper.readTree("{\"room\":\"" + ROOM + "\",\"roomAdmin\":true}"),
          claims(request).get("video"));
    }

    @Test
    void updateRoomMetadata_sendsTheMetadataAsAString() throws IOException {
      assertTrue(client().updateRoomMetadata(ROOM, "{\"recording\":{\"session\":\"s1\"}}"));

      Recorded request = only();
      assertEquals("/twirp/livekit.RoomService/UpdateRoomMetadata", request.path());
      assertEquals(ROOM, body(request).get("room").asText());
      assertEquals("{\"recording\":{\"session\":\"s1\"}}", body(request).get("metadata").asText());
      assertEquals(
          objectMapper.readTree("{\"room\":\"" + ROOM + "\",\"roomAdmin\":true}"),
          claims(request).get("video"));
    }

    @Test
    void resolveUrl_routesEveryCall() {
      VideoServerHttpClient routed =
          new VideoServerHttpClient(
              HttpClient.newHttpClient(),
              baseUrl,
              objectMapper,
              new LiveKitAccessTokens(config, objectMapper, Clock.fixed(NOW, ZoneOffset.UTC))) {
            @Override
            protected String resolveUrl(String url) {
              return url + "?service_id=node-1";
            }
          };

      routed.createRoom(ROOM, null);
      routed.isHealthy();

      assertEquals(
          List.of("service_id=node-1", "service_id=node-1"),
          requests.stream().map(Recorded::query).toList());
    }
  }

  @Nested
  class NotFound {

    @Test
    void deleteRoom_ofAMissingRoom_returnsFalse() {
      reply(404, "{\"code\":\"not_found\",\"msg\":\"requested room does not exist\"}");

      assertFalse(client().deleteRoom(ROOM));
    }

    @Test
    void updateRoomMetadata_ofAMissingRoom_returnsFalse() {
      reply(404, "{\"code\":\"not_found\",\"msg\":\"requested room does not exist\"}");

      assertFalse(client().updateRoomMetadata(ROOM, "{}"));
    }

    @Test
    void removeParticipant_notInTheRoom_isNotAnError() {
      reply(404, "{\"code\":\"not_found\",\"msg\":\"participant does not exist\"}");

      client().removeParticipant(ROOM, USER, NOW);

      assertEquals(1, requests.size());
    }

    @Test
    void listParticipants_ofAMissingRoom_isEmpty() {
      reply(404, "{\"code\":\"not_found\",\"msg\":\"requested room does not exist\"}");

      assertEquals(List.of(), client().listParticipants(ROOM));
    }

    @Test
    void getParticipant_notInTheRoom_isEmpty() {
      reply(404, "{\"code\":\"not_found\",\"msg\":\"participant does not exist\"}");

      assertTrue(client().getParticipant(ROOM, USER).isEmpty());
    }

    @Test
    void mutePublishedTrack_ofAMissingTrack_fails() {
      reply(404, "{\"code\":\"not_found\",\"msg\":\"track not found\"}");

      assertThrows(VideoServerException.class, () -> client().mutePublishedTrack(ROOM, USER, "TR"));
    }

    @Test
    void updateParticipantAttributes_ofAParticipantNotConnected_fails() {
      reply(404, "{\"code\":\"not_found\",\"msg\":\"participant does not exist\"}");

      VideoServerException error =
          assertThrows(
              VideoServerException.class,
              () -> client().updateParticipantAttributes(ROOM, USER, Map.of("hand_raised_at", "")));
      assertFalse(error instanceof VideoServerUnreachableException);
    }

    @Test
    void sendData_toAMissingRoom_fails() {
      reply(404, "{\"code\":\"not_found\",\"msg\":\"room not found\"}");

      assertThrows(
          VideoServerException.class,
          () -> client().sendData(ROOM, List.of(USER), "carbonio.moderation", new byte[] {1}));
    }

    @Test
    void notFoundFromTheMesh_withoutATwirpBody_fails() {
      replyText(404, "");

      VideoServerException error =
          assertThrows(VideoServerException.class, () -> client().deleteRoom(ROOM));
      assertFalse(error instanceof VideoServerUnreachableException);
    }
  }

  @Nested
  class Errors {

    @Test
    void rejectedRevocationTime_removesWithTheVideoServerCutoff() throws IOException {
      reply(
          400,
          "{\"code\":\"invalid_argument\",\"msg\":\"revoke_token_ts must be within 60 seconds of"
              + " current time\"}");

      client().removeParticipant(ROOM, USER, NOW);

      assertEquals(2, requests.size());
      assertTrue(body(requests.get(0)).has("revoke_token_ts"));
      assertFalse(body(requests.get(1)).has("revoke_token_ts"));
    }

    @Test
    void otherRejectedRequest_fails_asARejection() {
      reply(500, "{\"code\":\"internal\",\"msg\":\"boom\"}");

      VideoServerException error =
          assertThrows(VideoServerException.class, () -> client().createRoom(ROOM, null));
      assertFalse(error instanceof VideoServerUnreachableException);
      assertTrue(error.getDebugInfo().contains("(internal): boom"));
    }

    @Test
    void permissionDenied_fails_asARejection() {
      reply(403, "{\"code\":\"permission_denied\",\"msg\":\"no permissions to access the room\"}");

      VideoServerException error =
          assertThrows(
              VideoServerException.class, () -> client().removeParticipant(ROOM, USER, NOW));
      assertFalse(error instanceof VideoServerUnreachableException);
    }

    @Test
    void twirpUnavailable_fails_asUnreachable() {
      reply(503, "{\"code\":\"unavailable\",\"msg\":\"no nodes available\"}");

      assertThrows(VideoServerUnreachableException.class, () -> client().createRoom(ROOM, null));
    }

    @Test
    void meshWithoutAHealthyUpstream_fails_asUnreachable() {
      replyText(503, "no healthy upstream");

      assertThrows(VideoServerUnreachableException.class, () -> client().createRoom(ROOM, null));
    }

    @Test
    void closedPort_fails_asUnreachable() throws IOException {
      int port;
      try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
        port = socket.getLocalPort();
      }

      assertThrows(
          VideoServerUnreachableException.class,
          () -> client("http://127.0.0.1:" + port).createRoom(ROOM, null));
    }

    @Test
    void missingKeyPair_failsWithoutCallingTheVideoServer() {
      when(config.getApiSecret()).thenReturn(Optional.empty());

      assertThrows(VideoServerException.class, () -> client().createRoom(ROOM, null));
      assertTrue(requests.isEmpty());
    }
  }

  @Nested
  class AuthenticationFailure {

    @Test
    void withTheSameKeyPair_failsAfterOneCall() {
      replyText(401, "invalid token: square/go-jose: error in cryptographic primitive");

      VideoServerException error =
          assertThrows(VideoServerException.class, () -> client().createRoom(ROOM, null));
      assertFalse(error instanceof VideoServerUnreachableException);
      assertEquals(1, requests.size());
    }

    @Test
    void afterTheKeyPairChanged_retriesOnceWithTheNewPair() throws IOException {
      when(config.getApiKey())
          .thenReturn(Optional.of("test-key"))
          .thenReturn(Optional.of("rotated-key"));
      replyText(401, "invalid token");

      client().createRoom(ROOM, null);

      assertEquals(2, requests.size());
      assertEquals("test-key", claims(requests.get(0)).get("iss").asText());
      assertEquals("rotated-key", claims(requests.get(1)).get("iss").asText());
      assertNotEquals(requests.get(0).auth(), requests.get(1).auth());
    }
  }

  @Nested
  class Health {

    @Test
    void okFromTheRootPath_isHealthy() {
      replyText(200, "OK");

      assertTrue(client().isHealthy());
      Recorded request = only();
      assertEquals("GET", request.method());
      assertEquals("/", request.path());
    }

    @Test
    void notReady_isNotHealthy() {
      replyText(406, "Not Ready");

      assertFalse(client().isHealthy());
    }

    @Test
    void unreachable_isNotHealthy() throws IOException {
      int port;
      try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
        port = socket.getLocalPort();
      }

      assertFalse(client("http://127.0.0.1:" + port).isHealthy());
    }
  }
}
