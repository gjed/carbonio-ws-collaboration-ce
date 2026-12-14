// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.repository;

import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.data.model.StaleParticipant;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface ParticipantRepository {

  Optional<Participant> getById(String meetingId, String userId);

  Optional<Participant> getByUserId(String userId);

  Optional<Participant> getByQueueId(String queueId);

  List<Participant> getByMeetingId(String meetingId);

  Participant insert(Participant participant);

  Participant update(Participant participant);

  boolean remove(Participant participant);

  /** Deletes the participant unless they joined or rejoined the meeting after {@code since}. */
  boolean removeUnlessJoinedAfter(String meetingId, String userId, OffsetDateTime since);

  void clear(String meetingId);

  List<StaleParticipant> claimStaleParticipants(Duration staleParticipantAge);
}
