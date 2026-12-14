// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver;

import com.zextras.carbonio.chats.core.infrastructure.HealthIndicator;
import jakarta.annotation.Nullable;
import java.util.List;

public interface VideoServerService extends HealthIndicator {

  void startMeeting(String meetingId);

  void stopMeeting(String meetingId, List<String> participantUserIds);

  VideoServerConnection getConnection(String userId, String meetingId);

  void destroyMeetingParticipant(String userId, String meetingId);

  void kickMeetingParticipant(String userId, String meetingId);

  void muteAudioStream(String userId, String meetingId, String moderatorId);

  /** A non-null moderatorId tells the participant which moderator lowered their hand. */
  void setHandRaised(
      String userId, String meetingId, boolean raised, @Nullable String moderatorId);

  void probe();
}
