// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.repository;

import com.zextras.carbonio.chats.core.data.entity.Meeting;
import java.util.List;
import java.util.Optional;

public interface MeetingRepository {

  Optional<Meeting> getById(String meetingId);

  List<Meeting> getByRoomsIds(List<String> roomsIds);

  Optional<Meeting> getByRoomId(String roomId);

  Meeting insert(Meeting meeting);

  Meeting update(Meeting meeting);

  /**
   * Activates the {@link Meeting} setting its start time to the database clock, only if it is not
   * already active
   *
   * @param meeting {@link Meeting} to start
   * @return the {@link Meeting} refreshed with the stored start time, or empty if it was already
   *     active and nothing changed
   */
  Optional<Meeting> markStarted(Meeting meeting);

  /**
   * Deactivates the {@link Meeting} clearing its start time, only if it is currently active
   *
   * @param meeting {@link Meeting} to stop
   * @return true if this call ended the session, false if the meeting was already inactive
   */
  boolean markStopped(Meeting meeting);

  void delete(Meeting meeting);
}
