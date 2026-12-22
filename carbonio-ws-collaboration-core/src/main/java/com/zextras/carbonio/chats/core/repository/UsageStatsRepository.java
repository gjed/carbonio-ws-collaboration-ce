// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.repository;

import java.time.Duration;
import java.util.Map;

/** Database-wide aggregates, each computed in its own short read-only transaction. */
public interface UsageStatsRepository {

  Map<String, Long> countRoomsByType();

  Map<String, Long> countMembershipsByRoomType();

  long countMemberUsers();

  long countDistinctSendersWithin(Duration window);

  Map<String, Long> countMessagesByKind();

  long countAttachments();

  long sumAttachmentBytes();

  Map<String, Long> countMeetingsByType();
}
