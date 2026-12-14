// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.exception.VideoServerUnreachableException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerClient;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConnection;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerMonitor;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerParticipant;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerService;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.repository.MeetingRepository;
import jakarta.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Singleton
public class VideoServerServiceImpl implements VideoServerService {

  public static final String CONNECTION_PATH = "/services/videoserver";
  public static final String VIDEO_SERVER_NAME = "carbonio-videoserver";
  public static final String HAND_RAISED_AT = "hand_raised_at";
  public static final String MODERATION_TOPIC = "carbonio.moderation";
  public static final String MEETING_ID_METADATA = "meetingId";

  private static final DateTimeFormatter HAND_RAISED_AT_FORMAT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

  private final VideoServerClient videoServerClient;
  private final VideoServerMonitor videoServerMonitor;
  private final LiveKitAccessTokens accessTokens;
  private final MeetingRepository meetingRepository;
  private final ObjectMapper objectMapper;
  private final Clock clock;

  @Inject
  public VideoServerServiceImpl(
      VideoServerClient videoServerClient,
      VideoServerMonitor videoServerMonitor,
      LiveKitAccessTokens accessTokens,
      MeetingRepository meetingRepository,
      ObjectMapper objectMapper,
      Clock clock) {
    this.videoServerClient = videoServerClient;
    this.videoServerMonitor = videoServerMonitor;
    this.accessTokens = accessTokens;
    this.meetingRepository = meetingRepository;
    this.objectMapper = objectMapper;
    this.clock = clock;
  }

  @Override
  public void startMeeting(String meetingId, String sessionRoom) {
    VideoServerClient client = clientOf(meetingId).orElseGet(() -> clientForNewMeeting(meetingId));
    client.createRoom(sessionRoom, roomMetadata(meetingId, null));
    afterMeetingStarted(meetingId, client);
  }

  @Override
  public void stopMeeting(String meetingId, @Nullable String sessionRoom) {
    // meetings started before session rooms used the meeting id as their room name
    String room = sessionRoom == null ? meetingId : sessionRoom;
    try {
      clientOf(meetingId).ifPresent(node -> deleteRoom(node, room));
    } finally {
      afterMeetingStopped(meetingId);
    }
  }

  private void deleteRoom(VideoServerClient node, String room) {
    try {
      if (!node.deleteRoom(room)) {
        ChatsLogger.debug("Videoserver room " + room + " was already closed");
      }
    } catch (VideoServerUnreachableException e) {
      ChatsLogger.warn(
          String.format(
              "Videoserver room %s not deleted, the videoserver is unreachable: %s",
              room, e.getDebugInfo()));
    } catch (VideoServerException e) {
      ChatsLogger.warn(
          String.format("Deletion of videoserver room %s failed: %s", room, e.getDebugInfo()));
    }
  }

  @Override
  public VideoServerConnection getConnection(String userId, String meetingId) {
    String room =
        sessionRoomOf(meetingId)
            .orElseThrow(
                () ->
                    new VideoServerException(
                        "The meeting " + meetingId + " has no videoserver room"));
    VideoServerClient client =
        clientOf(meetingId)
            .orElseThrow(
                () ->
                    new VideoServerException(
                        "No video server is serving the meeting " + meetingId));
    client.createRoom(room, null);
    return new VideoServerConnection(
        connectionPath(meetingId, client), accessTokens.participantToken(userId, room));
  }

  @Override
  public void destroyMeetingParticipant(String userId, String meetingId) {
    removeParticipant(userId, meetingId, Instant.now(clock), "they leave the meeting anyway");
  }

  @Override
  public void kickMeetingParticipant(String userId, String meetingId) {
    removeParticipant(userId, meetingId, revocationCutoff(), "they are kicked anyway");
  }

  private Instant revocationCutoff() {
    // LiveKit revokes nbf < cutoff in whole seconds: the next second also covers a token refresh
    // issued during this one.
    return Instant.ofEpochSecond(Instant.now(clock).getEpochSecond() + 1);
  }

  private void removeParticipant(
      String userId, String meetingId, Instant revokeTokensIssuedBefore, String outcome) {
    Optional<String> room = sessionRoomOf(meetingId);
    Optional<VideoServerClient> node = room.flatMap(r -> clientOf(meetingId));
    if (node.isEmpty()) {
      return;
    }
    try {
      node.get().removeParticipant(room.get(), userId, revokeTokensIssuedBefore);
    } catch (VideoServerUnreachableException e) {
      ChatsLogger.warn(
          String.format(
              "Participant %s not removed from videoserver room %s: %s",
              userId, room.get(), e.getDebugInfo()));
    } catch (VideoServerException e) {
      ChatsLogger.warn(
          String.format(
              "Removal of participant %s from videoserver room %s failed, %s: %s",
              userId, room.get(), outcome, e.getDebugInfo()));
    }
  }

  @Override
  public void muteAudioStream(String userId, String meetingId, String moderatorId) {
    Optional<String> room = sessionRoomOf(meetingId);
    Optional<VideoServerClient> client = room.flatMap(r -> clientOf(meetingId));
    Optional<VideoServerParticipant> participant =
        client.flatMap(c -> c.getParticipant(room.get(), userId));
    if (participant.isEmpty()) {
      ChatsLogger.debug(
          String.format(
              "%s is not connected to the videoserver room of meeting %s, nothing to mute",
              userId, meetingId));
      return;
    }
    List<VideoServerParticipant.Track> microphones = participant.get().unmutedMicrophones();
    microphones.forEach(
        track -> client.get().mutePublishedTrack(room.get(), userId, track.sid()));
    if (!microphones.isEmpty()) {
      tellModeration(client.get(), room.get(), userId, "microphoneMuted", moderatorId);
    }
  }

  private void tellModeration(
      VideoServerClient node, String room, String userId, String type, String moderatorId) {
    String payload =
        String.format(
            "{\"type\":\"%s\",\"moderatorId\":\"%s\"}", type, UUID.fromString(moderatorId));
    try {
      node.sendData(
          room, List.of(userId), MODERATION_TOPIC, payload.getBytes(StandardCharsets.UTF_8));
    } catch (VideoServerException e) {
      ChatsLogger.warn(
          String.format(
              "%s in videoserver room %s was not told about %s by %s: %s",
              userId, room, type, moderatorId, e.getDebugInfo()));
    }
  }

  @Override
  public void setHandRaised(
      String userId, String meetingId, boolean raised, @Nullable String moderatorId) {
    String room =
        sessionRoomOf(meetingId)
            .orElseThrow(
                () ->
                    new VideoServerException(
                        "The meeting " + meetingId + " has no videoserver room"));
    VideoServerClient node =
        clientOf(meetingId)
            .orElseThrow(
                () ->
                    new VideoServerException(
                        "No video server is serving the meeting " + meetingId));
    VideoServerParticipant participant =
        node.getParticipant(room, userId)
            .orElseThrow(
                () ->
                    new VideoServerException(
                        String.format("%s is not connected to videoserver room %s", userId, room)));
    boolean raisedNow = !participant.attributes().getOrDefault(HAND_RAISED_AT, "").isEmpty();
    if (raisedNow == raised) {
      return;
    }
    node.updateParticipantAttributes(
        room,
        userId,
        Map.of(HAND_RAISED_AT, raised ? HAND_RAISED_AT_FORMAT.format(Instant.now(clock)) : ""));
    if (!raised && moderatorId != null) {
      tellModeration(node, room, userId, "handLowered", moderatorId);
    }
  }

  @Override
  public Optional<Set<String>> getConnectedIdentities(String meetingId) {
    Optional<String> room = sessionRoomOf(meetingId);
    Optional<VideoServerClient> node = room.flatMap(r -> clientOf(meetingId));
    if (node.isEmpty()) {
      return Optional.of(Set.of());
    }
    try {
      return Optional.of(
          node.get().listParticipants(room.get()).stream()
              .filter(VideoServerParticipant::isConnected)
              .map(VideoServerParticipant::identity)
              .collect(Collectors.toUnmodifiableSet()));
    } catch (VideoServerException e) {
      ChatsLogger.warn(
          String.format(
              "Participants of videoserver room %s not listed: %s", room.get(), e.getDebugInfo()));
      return Optional.empty();
    }
  }

  @Override
  public boolean isConnectedAgain(String meetingId, String identity, String leftSid) {
    Optional<String> room = sessionRoomOf(meetingId);
    Optional<VideoServerClient> node = room.flatMap(r -> clientOf(meetingId));
    return node.flatMap(n -> n.getParticipant(room.get(), identity))
        .filter(participant -> participant.isConnected() && !participant.sid().equals(leftSid))
        .isPresent();
  }

  @Override
  public void probe() {
    probeTargets()
        .forEach(
            (name, client) -> {
              if (client.isHealthy()) {
                videoServerMonitor.onHeartbeat(name);
              } else {
                ChatsLogger.debug("Video server '" + name + "' failed its health probe");
              }
            });
  }

  @Override
  public boolean isAlive() {
    return probeTargets().values().stream().anyMatch(VideoServerClient::isHealthy);
  }

  /** The session room of an active meeting. */
  protected Optional<String> sessionRoomOf(String meetingId) {
    return meetingRepository
        .getById(meetingId)
        .filter(meeting -> Boolean.TRUE.equals(meeting.getActive()))
        .map(Meeting::getSessionRoom);
  }

  /** Room metadata always carries the meeting id, which the recorder reads. */
  protected String roomMetadata(String meetingId, @Nullable String recordingSession) {
    ObjectNode metadata = objectMapper.createObjectNode();
    metadata.put(MEETING_ID_METADATA, UUID.fromString(meetingId).toString());
    if (recordingSession != null) {
      metadata.putObject("recording").put("session", recordingSession);
    }
    try {
      return objectMapper.writeValueAsString(metadata);
    } catch (JsonProcessingException e) {
      throw new VideoServerException("Could not write the videoserver room metadata", e);
    }
  }

  /** The node already serving the meeting, if any. */
  protected Optional<VideoServerClient> clientOf(String meetingId) {
    return Optional.of(videoServerClient);
  }

  protected VideoServerClient clientForNewMeeting(String meetingId) {
    return videoServerClient;
  }

  /** Called when a meeting starts, after its room is open on the chosen node. */
  protected void afterMeetingStarted(String meetingId, VideoServerClient client) {}

  protected void afterMeetingStopped(String meetingId) {}

  protected String connectionPath(String meetingId, VideoServerClient client) {
    return CONNECTION_PATH;
  }

  protected Map<String, VideoServerClient> probeTargets() {
    return Map.of(VIDEO_SERVER_NAME, videoServerClient);
  }
}
