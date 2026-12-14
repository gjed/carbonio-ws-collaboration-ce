// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver.impl;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.exception.VideoServerUnreachableException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.DeferredVideoServerCalls;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerClient;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConnection;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerMonitor;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerParticipant;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerService;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.repository.MeetingRepository;
import com.zextras.carbonio.chats.core.repository.ParticipantRepository;
import jakarta.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Singleton
public class VideoServerServiceImpl implements VideoServerService {

  public static final String CONNECTION_PATH = "/services/videoserver";
  public static final String VIDEO_SERVER_NAME = "carbonio-videoserver";
  public static final String HAND_RAISED_AT = "hand_raised_at";
  public static final String MODERATION_TOPIC = "carbonio.moderation";

  private static final DateTimeFormatter HAND_RAISED_AT_FORMAT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

  private final VideoServerClient videoServerClient;
  private final VideoServerMonitor videoServerMonitor;
  private final LiveKitAccessTokens accessTokens;
  private final MeetingRepository meetingRepository;
  private final ParticipantRepository participantRepository;
  private final DeferredVideoServerCalls deferredCalls;
  private final Clock clock;

  @Inject
  public VideoServerServiceImpl(
      VideoServerClient videoServerClient,
      VideoServerMonitor videoServerMonitor,
      LiveKitAccessTokens accessTokens,
      MeetingRepository meetingRepository,
      ParticipantRepository participantRepository,
      DeferredVideoServerCalls deferredCalls,
      Clock clock) {
    this.videoServerClient = videoServerClient;
    this.videoServerMonitor = videoServerMonitor;
    this.accessTokens = accessTokens;
    this.meetingRepository = meetingRepository;
    this.participantRepository = participantRepository;
    this.deferredCalls = deferredCalls;
    this.clock = clock;
  }

  @Override
  public void startMeeting(String meetingId) {
    openRoom(meetingId);
  }

  @Override
  public void stopMeeting(String meetingId, List<String> participantUserIds) {
    OffsetDateTime stoppedSession = activeSession(meetingId).orElse(null);
    Optional<VideoServerClient> client = clientOf(meetingId);
    afterMeetingStopped(meetingId);
    client.ifPresent(
        node ->
            deferredCalls.schedule(
                "Deletion of videoserver room " + meetingId,
                () -> {
                  try {
                    deleteRoomUnlessRestarted(meetingId, node, stoppedSession);
                  } finally {
                    removeUnlessRejoined(participantUserIds, meetingId, node);
                  }
                }));
  }

  private void deleteRoomUnlessRestarted(
      String meetingId, VideoServerClient client, @Nullable OffsetDateTime stoppedSession) {
    Optional<OffsetDateTime> session = activeSession(meetingId);
    boolean restarted =
        session.isPresent() && (stoppedSession == null || !session.get().isEqual(stoppedSession));
    if (restarted && clientOf(meetingId).filter(client::equals).isPresent()) {
      ChatsLogger.info("Videoserver room " + meetingId + " kept: the meeting was restarted on it");
      return;
    }
    if (!client.deleteRoom(meetingId)) {
      ChatsLogger.debug("Videoserver room " + meetingId + " was already closed");
    }
  }

  private Optional<OffsetDateTime> activeSession(String meetingId) {
    return meetingRepository
        .getById(meetingId)
        .filter(meeting -> Boolean.TRUE.equals(meeting.getActive()))
        .map(Meeting::getStartedAt);
  }

  @Override
  public VideoServerConnection getConnection(String userId, String meetingId) {
    VideoServerClient client =
        clientOf(meetingId)
            .orElseThrow(
                () ->
                    new VideoServerException(
                        "No video server is serving the meeting " + meetingId));
    client.createRoom(meetingId);
    return new VideoServerConnection(
        connectionPath(meetingId, client), accessTokens.participantToken(userId, meetingId));
  }

  @Override
  public void destroyMeetingParticipant(String userId, String meetingId) {
    clientOf(meetingId)
        .ifPresent(
            client -> {
              try {
                client.removeParticipant(meetingId, userId, Instant.now(clock));
              } catch (VideoServerUnreachableException e) {
                ChatsLogger.warn(
                    String.format(
                        "Participant %s not removed from videoserver room %s: %s",
                        userId, meetingId, e.getDebugInfo()));
              } catch (VideoServerException e) {
                ChatsLogger.warn(
                    String.format(
                        "Removal of participant %s from videoserver room %s failed, they leave the"
                            + " meeting anyway: %s",
                        userId, meetingId, e.getDebugInfo()));
              }
            });
  }

  @Override
  public void kickMeetingParticipant(String userId, String meetingId) {
    clientOf(meetingId)
        .ifPresent(
            client ->
                deferredCalls.schedule(
                    String.format(
                        "Removal of kicked participant %s from videoserver room %s",
                        userId, meetingId),
                    () -> removeUnlessRejoined(List.of(userId), meetingId, client)));
  }

  private void removeUnlessRejoined(
      List<String> userIds, String meetingId, VideoServerClient meetingNode) {
    List<String> formerParticipants = new ArrayList<>();
    for (String userId : userIds) {
      if (participantRepository.getById(meetingId, userId).isPresent()) {
        ChatsLogger.info(
            String.format(
                "%s not removed from videoserver room %s, they joined the meeting again",
                userId, meetingId));
      } else {
        formerParticipants.add(userId);
      }
    }
    if (formerParticipants.isEmpty()) {
      return;
    }
    Instant revokeTokensIssuedBefore = revocationCutoff();
    revocationTargets(meetingNode)
        .forEach(node -> removeFrom(node, meetingId, formerParticipants, revokeTokensIssuedBefore));
  }

  private Instant revocationCutoff() {
    // LiveKit revokes nbf < cutoff in whole seconds: the next second also covers this one.
    return Instant.ofEpochSecond(Instant.now(clock).getEpochSecond() + 1);
  }

  private void removeFrom(
      VideoServerClient node,
      String meetingId,
      List<String> userIds,
      Instant revokeTokensIssuedBefore) {
    for (String userId : userIds) {
      try {
        node.removeParticipant(meetingId, userId, revokeTokensIssuedBefore);
      } catch (VideoServerUnreachableException e) {
        ChatsLogger.warn(
            String.format(
                "Tokens for videoserver room %s not revoked, the videoserver is unreachable: %s",
                meetingId, e.getDebugInfo()));
        return;
      } catch (VideoServerException e) {
        ChatsLogger.warn(
            String.format(
                "Removal of %s from videoserver room %s with their tokens failed: %s",
                userId, meetingId, e.getDebugInfo()));
      }
    }
  }

  @Override
  public void muteAudioStream(String userId, String meetingId, String moderatorId) {
    Optional<VideoServerClient> client = clientOf(meetingId);
    Optional<VideoServerParticipant> participant =
        client.flatMap(c -> c.getParticipant(meetingId, userId));
    if (participant.isEmpty()) {
      ChatsLogger.debug(
          String.format(
              "%s is not connected to videoserver room %s, nothing to mute", userId, meetingId));
      return;
    }
    List<VideoServerParticipant.Track> microphones = participant.get().unmutedMicrophones();
    microphones.forEach(track -> client.get().mutePublishedTrack(meetingId, userId, track.sid()));
    if (!microphones.isEmpty()) {
      tellModeration(client.get(), meetingId, userId, "microphoneMuted", moderatorId);
    }
  }

  private void tellModeration(
      VideoServerClient node, String meetingId, String userId, String type, String moderatorId) {
    String payload =
        String.format(
            "{\"type\":\"%s\",\"moderatorId\":\"%s\"}", type, UUID.fromString(moderatorId));
    try {
      node.sendData(
          meetingId, List.of(userId), MODERATION_TOPIC, payload.getBytes(StandardCharsets.UTF_8));
    } catch (VideoServerException e) {
      ChatsLogger.warn(
          String.format(
              "%s in videoserver room %s was not told about %s by %s: %s",
              userId, meetingId, type, moderatorId, e.getDebugInfo()));
    }
  }

  @Override
  public void setHandRaised(
      String userId, String meetingId, boolean raised, @Nullable String moderatorId) {
    VideoServerClient node =
        clientOf(meetingId)
            .orElseThrow(
                () ->
                    new VideoServerException(
                        "No video server is serving the meeting " + meetingId));
    VideoServerParticipant participant =
        node.getParticipant(meetingId, userId)
            .orElseThrow(
                () ->
                    new VideoServerException(
                        String.format(
                            "%s is not connected to videoserver room %s", userId, meetingId)));
    boolean raisedNow = !participant.attributes().getOrDefault(HAND_RAISED_AT, "").isEmpty();
    if (raisedNow == raised) {
      return;
    }
    node.updateParticipantAttributes(
        meetingId,
        userId,
        Map.of(HAND_RAISED_AT, raised ? HAND_RAISED_AT_FORMAT.format(Instant.now(clock)) : ""));
    if (!raised && moderatorId != null) {
      tellModeration(node, meetingId, userId, "handLowered", moderatorId);
    }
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

  /** The node already serving the meeting, if any. */
  protected Optional<VideoServerClient> clientOf(String meetingId) {
    return Optional.of(videoServerClient);
  }

  protected VideoServerClient clientForNewMeeting(String meetingId) {
    return videoServerClient;
  }

  /** Every node that accepts the meeting's tokens, the one serving the meeting first. */
  protected Collection<VideoServerClient> revocationTargets(VideoServerClient meetingNode) {
    return List.of(meetingNode);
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

  private VideoServerClient openRoom(String meetingId) {
    VideoServerClient client = clientOf(meetingId).orElseGet(() -> clientForNewMeeting(meetingId));
    client.createRoom(meetingId);
    afterMeetingStarted(meetingId, client);
    return client;
  }
}
