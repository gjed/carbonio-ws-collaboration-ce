// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.utils;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerMonitor;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.impl.VideoServerServiceImpl;
import com.zextras.carbonio.chats.core.repository.MeetingRepository;
import com.zextras.carbonio.chats.core.repository.ParticipantRepository;
import com.zextras.carbonio.chats.it.entity.ParticipantBuilder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Singleton
public class MeetingTestUtils {

  private final MeetingRepository meetingRepository;
  private final ParticipantRepository participantRepository;
  private final VideoServerMonitor videoServerMonitor;

  @Inject
  public MeetingTestUtils(
      MeetingRepository meetingRepository,
      ParticipantRepository participantRepository,
      VideoServerMonitor videoServerMonitor) {
    this.meetingRepository = meetingRepository;
    this.participantRepository = participantRepository;
    this.videoServerMonitor = videoServerMonitor;
  }

  public UUID generateAndSaveMeeting(UUID roomId, List<ParticipantBuilder> participantBuilders) {
    return generateAndSaveMeeting(roomId, MeetingType.PERMANENT, participantBuilders, false);
  }

  public UUID generateAndSaveMeeting(
      UUID roomId,
      MeetingType meetingType,
      List<ParticipantBuilder> participantBuilders,
      Boolean active) {
    Meeting meeting =
        meetingRepository.insert(
            Meeting.create()
                .id(UUID.randomUUID().toString())
                .name("Test Meeting for " + roomId.toString())
                .meetingType(meetingType)
                .roomId(roomId.toString()));
    meeting.participants(
        participantBuilders.stream()
            .map(participantBuilder -> participantBuilder.build(meeting))
            .toList());
    meeting.active(active).sessionRoom(Boolean.TRUE.equals(active) ? sessionRoomOf(meeting) : null);
    meetingRepository.update(meeting);
    return UUID.fromString(meeting.getId());
  }

  public Optional<Meeting> getMeetingById(UUID meetingId) {
    return meetingRepository.getById(meetingId.toString());
  }

  public Optional<Participant> getParticipant(UUID meetingId, String userId) {
    return participantRepository.getById(meetingId.toString(), userId);
  }

  public Meeting setMeetingActive(UUID meetingId, boolean active) {
    Meeting meeting = meetingRepository.getById(meetingId.toString()).orElseThrow();
    return meetingRepository.update(
        meeting.active(active).sessionRoom(active ? sessionRoomOf(meeting) : null));
  }

  /** The videoserver room of an active fixture meeting: distinct from the meeting id. */
  public static String sessionRoomOf(UUID meetingId) {
    return UUID.nameUUIDFromBytes(("session:" + meetingId).getBytes(StandardCharsets.UTF_8))
        .toString();
  }

  private static String sessionRoomOf(Meeting meeting) {
    return sessionRoomOf(UUID.fromString(meeting.getId()));
  }

  public UUID generateAndSaveActiveMeeting(
      UUID roomId, List<ParticipantBuilder> participantBuilders) {
    return generateAndSaveMeeting(roomId, MeetingType.PERMANENT, participantBuilders, true);
  }

  public void openVideoServerAvailability() {
    videoServerMonitor.onHeartbeat(VideoServerServiceImpl.VIDEO_SERVER_NAME);
  }

  public void closeVideoServerAvailability() {
    videoServerMonitor.onBrokerLost();
    videoServerMonitor.onBrokerRecovered();
  }
}
