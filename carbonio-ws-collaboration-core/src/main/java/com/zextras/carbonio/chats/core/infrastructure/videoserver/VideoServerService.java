// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver;

import com.zextras.carbonio.chats.core.infrastructure.HealthIndicator;

public interface VideoServerService extends HealthIndicator {

  void startMeeting(String meetingId);

  void stopMeeting(String meetingId);

  VideoServerConnection getConnection(String userId, String meetingId);

  void destroyMeetingParticipant(String userId, String meetingId);

  void kickMeetingParticipant(String userId, String meetingId);

  void muteAudioStream(String userId, String meetingId);

  void probe();
}
