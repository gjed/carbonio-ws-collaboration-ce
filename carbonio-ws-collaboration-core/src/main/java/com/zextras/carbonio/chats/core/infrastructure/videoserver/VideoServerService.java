// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver;

import com.zextras.carbonio.chats.core.infrastructure.HealthIndicator;
import jakarta.annotation.Nullable;
import java.util.Optional;
import java.util.Set;

public interface VideoServerService extends HealthIndicator {

  void startMeeting(String meetingId, String sessionRoom);

  /** A null session room is a meeting started before session rooms. */
  void stopMeeting(String meetingId, @Nullable String sessionRoom);

  VideoServerConnection getConnection(String userId, String meetingId);

  void destroyMeetingParticipant(String userId, String meetingId);

  void kickMeetingParticipant(String userId, String meetingId);

  void muteAudioStream(String userId, String meetingId, String moderatorId);

  /** A non-null moderatorId tells the participant which moderator lowered their hand. */
  void setHandRaised(String userId, String meetingId, boolean raised, @Nullable String moderatorId);

  /**
   * Identities connected to the meeting's session room, empty when no room or node serves the
   * meeting; an empty optional when the videoserver cannot tell.
   */
  Optional<Set<String>> getConnectedIdentities(String meetingId);

  /**
   * Whether a connection of the identity other than {@code leftSid} is in the meeting's session
   * room.
   *
   * @throws com.zextras.carbonio.chats.core.exception.VideoServerException when the videoserver
   *     cannot tell
   */
  boolean isConnectedAgain(String meetingId, String identity, String leftSid);

  void probe();
}
