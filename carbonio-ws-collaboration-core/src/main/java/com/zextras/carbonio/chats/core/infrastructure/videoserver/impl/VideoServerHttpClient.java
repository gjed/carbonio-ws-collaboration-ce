// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.exception.VideoServerUnreachableException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerClient;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerParticipant;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import jakarta.annotation.Nullable;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

public class VideoServerHttpClient implements VideoServerClient {

  public static final Duration TIMEOUT = Duration.ofMillis(5000);

  private static final String ROOM_SERVICE_PATH = "/twirp/livekit.RoomService/";
  private static final String HEALTH_PATH = "/";
  private static final String NOT_FOUND = "not_found";
  private static final String INVALID_ARGUMENT = "invalid_argument";
  private static final String UNAVAILABLE = "unavailable";

  private final HttpClient httpClient;
  private final String videoServerUrl;
  private final ObjectMapper objectMapper;
  private final LiveKitAccessTokens accessTokens;

  public VideoServerHttpClient(
      HttpClient httpClient,
      String videoServerUrl,
      ObjectMapper objectMapper,
      LiveKitAccessTokens accessTokens) {
    this.httpClient = httpClient;
    this.videoServerUrl = videoServerUrl;
    this.objectMapper = objectMapper;
    this.accessTokens = accessTokens;
  }

  @Override
  public void createRoom(String room, @Nullable String metadata) {
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("name", room);
    if (metadata != null) {
      request.put("metadata", metadata);
    }
    call("CreateRoom", request, accessTokens::roomCreateToken)
        .orElseThrow(() -> new VideoServerException("Videoserver room " + room + " not created"));
  }

  @Override
  public boolean deleteRoom(String room) {
    return call("DeleteRoom", Map.of("room", room), accessTokens::roomCreateToken).isPresent();
  }

  @Override
  public boolean updateRoomMetadata(String room, String metadata) {
    return call(
            "UpdateRoomMetadata",
            Map.of("room", room, "metadata", metadata),
            apiKey -> accessTokens.roomAdminToken(apiKey, room))
        .isPresent();
  }

  @Override
  public void removeParticipant(
      String room, String identity, @Nullable Instant revokeTokensIssuedBefore) {
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("room", room);
    request.put("identity", identity);
    if (revokeTokensIssuedBefore != null) {
      request.put("revoke_token_ts", revokeTokensIssuedBefore.getEpochSecond());
    }
    try {
      call("RemoveParticipant", request, apiKey -> accessTokens.roomAdminToken(apiKey, room));
    } catch (TwirpException e) {
      if (revokeTokensIssuedBefore == null || !INVALID_ARGUMENT.equals(e.code())) {
        throw e;
      }
      ChatsLogger.warn(
          String.format(
              "Videoserver refused the token revocation time for %s in room %s (clock skew?),"
                  + " removing with the videoserver's own cutoff",
              identity, room));
      call(
          "RemoveParticipant",
          Map.of("room", room, "identity", identity),
          apiKey -> accessTokens.roomAdminToken(apiKey, room));
    }
  }

  @Override
  public Optional<VideoServerParticipant> getParticipant(String room, String identity) {
    return call(
            "GetParticipant",
            Map.of("room", room, "identity", identity),
            apiKey -> accessTokens.roomAdminToken(apiKey, room))
        .map(this::toParticipant);
  }

  @Override
  public List<VideoServerParticipant> listParticipants(String room) {
    List<VideoServerParticipant> participants = new ArrayList<>();
    call(
            "ListParticipants",
            Map.of("room", room),
            apiKey -> accessTokens.roomAdminToken(apiKey, room))
        .ifPresent(
            response ->
                response
                    .path("participants")
                    .forEach(participant -> participants.add(toParticipant(participant))));
    return List.copyOf(participants);
  }

  @Override
  public void mutePublishedTrack(String room, String identity, String trackSid) {
    call(
            "MutePublishedTrack",
            Map.of("room", room, "identity", identity, "track_sid", trackSid, "muted", true),
            apiKey -> accessTokens.roomAdminToken(apiKey, room))
        .orElseThrow(
            () ->
                new VideoServerException(
                    String.format(
                        "Track %s of %s not found in videoserver room %s",
                        trackSid, identity, room)));
  }

  @Override
  public void updateParticipantAttributes(
      String room, String identity, Map<String, String> attributes) {
    call(
            "UpdateParticipant",
            Map.of("room", room, "identity", identity, "attributes", attributes),
            apiKey -> accessTokens.roomAdminToken(apiKey, room))
        .orElseThrow(
            () ->
                new VideoServerException(
                    String.format("%s is not connected to videoserver room %s", identity, room)));
  }

  @Override
  public void sendData(String room, List<String> destinationIdentities, String topic, byte[] data) {
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("room", room);
    request.put("data", Base64.getEncoder().encodeToString(data));
    request.put("kind", "RELIABLE");
    request.put("destination_identities", destinationIdentities);
    request.put("topic", topic);
    call("SendData", request, apiKey -> accessTokens.roomAdminToken(apiKey, room))
        .orElseThrow(
            () -> new VideoServerException("Videoserver room " + room + " not found for SendData"));
  }

  @Override
  public boolean isHealthy() {
    try {
      return send(HttpRequest.newBuilder(uri(HEALTH_PATH)).timeout(TIMEOUT).GET().build())
              .statusCode()
          == 200;
    } catch (VideoServerException e) {
      return false;
    }
  }

  protected String resolveUrl(String url) {
    return url;
  }

  private Optional<JsonNode> call(
      String method, Map<String, Object> request, Function<LiveKitApiKey, String> tokenFor) {
    String body;
    try {
      body = objectMapper.writeValueAsString(request);
    } catch (JsonProcessingException e) {
      throw new VideoServerException("Unable to write the videoserver " + method + " request", e);
    }
    LiveKitApiKey apiKey = accessTokens.apiKey();
    HttpResponse<String> response = post(method, body, tokenFor.apply(apiKey));
    if (response.statusCode() == 401) {
      LiveKitApiKey current = accessTokens.apiKey();
      if (!current.equals(apiKey)) {
        response = post(method, body, tokenFor.apply(current));
      }
    }
    if (response.statusCode() == 200) {
      return Optional.of(readTree(method, response.body()));
    }
    TwirpError error = readError(response);
    if (NOT_FOUND.equals(error.code())) {
      return Optional.empty();
    }
    String debugInfo =
        String.format(
            "Videoserver %s failed with status %d%s: %s",
            method,
            response.statusCode(),
            error.code() == null ? "" : " (" + error.code() + ")",
            error.message());
    if (UNAVAILABLE.equals(error.code())
        || (error.code() == null && List.of(502, 503, 504).contains(response.statusCode()))) {
      throw new VideoServerUnreachableException(debugInfo);
    }
    throw new TwirpException(error.code(), debugInfo);
  }

  private HttpResponse<String> post(String method, String body, String token) {
    return send(
        HttpRequest.newBuilder(uri(ROOM_SERVICE_PATH + method))
            .timeout(TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + token)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build());
  }

  private HttpResponse<String> send(HttpRequest request) {
    try {
      return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new VideoServerUnreachableException(
          "Videoserver not reachable at " + request.uri().getPath(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new VideoServerUnreachableException(
          "Interrupted while calling the videoserver at " + request.uri().getPath(), e);
    }
  }

  private URI uri(String path) {
    return URI.create(resolveUrl(videoServerUrl + path));
  }

  private TwirpError readError(HttpResponse<String> response) {
    try {
      JsonNode error = objectMapper.readTree(response.body());
      if (error != null && error.hasNonNull("code")) {
        return new TwirpError(error.get("code").asText(), error.path("msg").asText());
      }
    } catch (JsonProcessingException e) {
      // not a Twirp error: the mesh or the authentication layer answered in plain text
    }
    return new TwirpError(null, response.body());
  }

  private JsonNode readTree(String method, String body) {
    try {
      return objectMapper.readTree(body);
    } catch (JsonProcessingException e) {
      throw new VideoServerException("Unreadable videoserver " + method + " response", e);
    }
  }

  private VideoServerParticipant toParticipant(JsonNode participant) {
    List<VideoServerParticipant.Track> tracks = new ArrayList<>();
    participant
        .path("tracks")
        .forEach(
            track ->
                tracks.add(
                    new VideoServerParticipant.Track(
                        track.path("sid").asText(),
                        track.path("source").asText(),
                        track.path("muted").asBoolean(false))));
    Map<String, String> attributes = new LinkedHashMap<>();
    participant
        .path("attributes")
        .properties()
        .forEach(attribute -> attributes.put(attribute.getKey(), attribute.getValue().asText()));
    return new VideoServerParticipant(
        participant.path("identity").asText(),
        participant.path("sid").asText(),
        participant.path("state").asText(),
        List.copyOf(tracks),
        Map.copyOf(attributes));
  }

  private record TwirpError(@Nullable String code, String message) {}

  private static final class TwirpException extends VideoServerException {

    private final transient String code;

    private TwirpException(@Nullable String code, String debugInfo) {
      super(debugInfo);
      this.code = code;
    }

    private String code() {
      return code;
    }
  }
}
