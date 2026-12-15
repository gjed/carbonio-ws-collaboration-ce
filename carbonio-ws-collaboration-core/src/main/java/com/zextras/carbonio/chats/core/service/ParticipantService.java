// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service;

import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.data.entity.Room;
import com.zextras.carbonio.chats.core.data.type.JoinStatus;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConnection;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.AudioStreamSettingsDto;
import com.zextras.carbonio.chats.model.HandStatusDto;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

public interface ParticipantService {

  JoinStatus insertMeetingParticipant(UUID meetingId, UserPrincipal currentUser);

  void removeMeetingParticipant(UUID meetingId, UserPrincipal currentUser);

  void removeMeetingParticipant(Meeting meeting, Room room, UUID userId);

  void removeMeetingParticipant(UUID queueId);

  void removeStaleParticipants(Duration staleParticipantAge);

  /**
   * Removes a participant who is not connected to the videoserver, unless they joined or rejoined
   * the meeting after {@code notJoinedAfter}. Returns whether they were removed.
   */
  boolean removeDisconnectedParticipant(
      Meeting meeting, String userId, OffsetDateTime notJoinedAfter);

  void kickMeetingParticipant(UUID meetingId, UUID userId, UserPrincipal currentUser);

  void updateAudioStream(
      UUID meetingId, AudioStreamSettingsDto audioStreamSettingsDto, UserPrincipal currentUser);

  VideoServerConnection getMediaConnection(UUID meetingId, UserPrincipal currentUser);

  void updateHandStatus(UUID meetingId, HandStatusDto handStatusDto, UserPrincipal currentUser);

  void clear(UUID meetingId);

  /**
   * Fails with not found unless the user is a participant of the meeting, or stopped being one in
   * the last ten minutes as seen by this instance.
   */
  void validateCurrentOrRecentParticipant(UUID meetingId, UserPrincipal currentUser);

  Optional<Participant> getByQueueId(UUID queueId);
}
