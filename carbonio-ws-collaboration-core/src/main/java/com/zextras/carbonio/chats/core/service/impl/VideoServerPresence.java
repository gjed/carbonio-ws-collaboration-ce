// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerService;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.repository.MeetingRepository;
import com.zextras.carbonio.chats.core.service.ParticipantService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Keeps meeting participants in step with the videoserver: LiveKit webhooks remove a participant
 * whose connection left, and a periodic reconciliation removes participants that LiveKit has not
 * listed for {@link #ABSENCE_LIMIT}, which also covers lost webhooks and participants that never
 * connected.
 */
@Singleton
public class VideoServerPresence {

  public static final Duration RECONCILIATION_INTERVAL = Duration.ofSeconds(20);
  public static final Duration ABSENCE_LIMIT = Duration.ofSeconds(60);

  static final String PARTICIPANT_JOINED = "participant_joined";
  static final String PARTICIPANT_LEFT = "participant_left";
  static final String PARTICIPANT_CONNECTION_ABORTED = "participant_connection_aborted";
  static final String ROOM_FINISHED = "room_finished";

  private final MeetingRepository meetingRepository;
  private final ParticipantService participantService;
  private final VideoServerService videoServerService;
  private final Clock clock;
  private final ScheduledExecutorService scheduler;
  private final Map<ParticipantKey, OffsetDateTime> absentSince = new ConcurrentHashMap<>();

  @Inject
  public VideoServerPresence(
      MeetingRepository meetingRepository,
      ParticipantService participantService,
      VideoServerService videoServerService,
      Clock clock) {
    this(
        meetingRepository,
        participantService,
        videoServerService,
        clock,
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("VideoServerPresence").daemon().factory()));
  }

  VideoServerPresence(
      MeetingRepository meetingRepository,
      ParticipantService participantService,
      VideoServerService videoServerService,
      Clock clock,
      ScheduledExecutorService scheduler) {
    this.meetingRepository = meetingRepository;
    this.participantService = participantService;
    this.videoServerService = videoServerService;
    this.clock = clock;
    this.scheduler = scheduler;
  }

  public void start() {
    scheduler.scheduleWithFixedDelay(
        this::reconcile,
        RECONCILIATION_INTERVAL.toSeconds(),
        RECONCILIATION_INTERVAL.toSeconds(),
        TimeUnit.SECONDS);
    ChatsLogger.info(
        String.format(
            "Videoserver presence reconciliation scheduled every %ds, absence limit %ds",
            RECONCILIATION_INTERVAL.toSeconds(), ABSENCE_LIMIT.toSeconds()));
  }

  /** Returns false when the event could not be handled now and should be delivered again. */
  public boolean onWebhook(JsonNode event) {
    String type = event.path("event").asText();
    String room = event.path("room").path("name").asText();
    if (room.isEmpty()) {
      return true;
    }
    Optional<Meeting> meeting =
        meetingRepository
            .getBySessionRoom(room)
            .filter(m -> Boolean.TRUE.equals(m.getActive()));
    if (meeting.isEmpty()) {
      ChatsLogger.debug(
          String.format("Videoserver webhook %s ignored: no active meeting has room %s", type, room));
      return true;
    }
    JsonNode participant = event.path("participant");
    return switch (type) {
      case PARTICIPANT_JOINED -> {
        absentSince.remove(
            new ParticipantKey(meeting.get().getId(), participant.path("identity").asText()));
        yield true;
      }
      case PARTICIPANT_LEFT, PARTICIPANT_CONNECTION_ABORTED ->
          onParticipantLeft(meeting.get(), participant);
      case ROOM_FINISHED -> {
        reconcile(meeting.get());
        yield true;
      }
      default -> true;
    };
  }

  private boolean onParticipantLeft(Meeting meeting, JsonNode participant) {
    String identity = participant.path("identity").asText();
    if (meeting.getParticipants().stream().noneMatch(p -> p.getUserId().equals(identity))) {
      return true;
    }
    try {
      if (videoServerService.isConnectedAgain(
          meeting.getId(), identity, participant.path("sid").asText())) {
        ChatsLogger.info(
            String.format(
                "%s kept in meeting %s: they are connected to the videoserver again",
                identity, meeting.getId()));
        return true;
      }
    } catch (VideoServerException e) {
      ChatsLogger.warn(
          String.format(
              "Could not tell whether %s is still connected to meeting %s: %s",
              identity, meeting.getId(), e.getDebugInfo()));
      return false;
    }
    if (participantService.removeDisconnectedParticipant(
        meeting, identity, connectedAt(participant))) {
      ChatsLogger.info(
          String.format(
              "%s removed from meeting %s: they left the videoserver room",
              identity, meeting.getId()));
    } else {
      ChatsLogger.info(
          String.format(
              "%s kept in meeting %s: they joined it again after the connection that left",
              identity, meeting.getId()));
    }
    return true;
  }

  private static OffsetDateTime connectedAt(JsonNode participant) {
    long millis = participant.path("joinedAtMs").asLong(0);
    if (millis <= 0) {
      millis = participant.path("joinedAt").asLong(0) * 1000;
    }
    return Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC);
  }

  void reconcile() {
    try {
      List<Meeting> meetings = meetingRepository.getActive();
      Set<String> activeMeetings =
          meetings.stream().map(Meeting::getId).collect(Collectors.toSet());
      absentSince.keySet().removeIf(key -> !activeMeetings.contains(key.meetingId()));
      meetings.forEach(this::reconcile);
    } catch (RuntimeException e) {
      ChatsLogger.error("Videoserver presence reconciliation failed", e);
    }
  }

  private void reconcile(Meeting meeting) {
    Optional<Set<String>> connected = videoServerService.getConnectedIdentities(meeting.getId());
    if (connected.isEmpty()) {
      return;
    }
    OffsetDateTime now = OffsetDateTime.now(clock);
    for (Participant participant : meeting.getParticipants()) {
      ParticipantKey key = new ParticipantKey(meeting.getId(), participant.getUserId());
      if (connected.get().contains(participant.getUserId())) {
        absentSince.remove(key);
        continue;
      }
      OffsetDateTime since = absentSince.computeIfAbsent(key, k -> now);
      if (since.plus(ABSENCE_LIMIT).isAfter(now)) {
        continue;
      }
      absentSince.remove(key);
      if (participantService.removeDisconnectedParticipant(
          meeting, participant.getUserId(), since)) {
        ChatsLogger.info(
            String.format(
                "%s removed from meeting %s: not connected to the videoserver for %ds",
                participant.getUserId(), meeting.getId(), ABSENCE_LIMIT.toSeconds()));
      }
    }
  }

  private record ParticipantKey(String meetingId, String userId) {}
}
