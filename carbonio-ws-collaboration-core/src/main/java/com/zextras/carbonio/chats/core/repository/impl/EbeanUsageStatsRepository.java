// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.repository.impl;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.repository.UsageStatsRepository;
import io.ebean.Database;
import io.ebean.SqlRow;
import io.ebean.annotation.Transactional;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Singleton
public class EbeanUsageStatsRepository implements UsageStatsRepository {

  private static final String ROOMS_BY_TYPE_SQL =
      "SELECT type AS label, count(*) AS total FROM chats.room GROUP BY type";

  private static final String MEMBERSHIPS_BY_ROOM_TYPE_SQL =
      "SELECT r.type AS label, count(*) AS total"
          + " FROM chats.subscription s JOIN chats.room r ON r.id = s.room_id GROUP BY r.type";

  private static final String MEMBER_USERS_SQL =
      "SELECT count(DISTINCT user_id) AS total FROM chats.subscription WHERE external IS NOT TRUE";

  private static final String DISTINCT_SENDERS_SQL =
      "SELECT count(DISTINCT sender_id) AS total FROM chats.message"
          + " WHERE created_at >= now() - make_interval(secs => :seconds)";

  private static final String MESSAGES_BY_KIND_SQL =
      """
      SELECT CASE
               WHEN deleted THEN 'deleted'
               WHEN forwarded THEN 'forwarded'
               WHEN attachment_id IS NOT NULL THEN 'attachment'
               WHEN reply_to_id IS NOT NULL THEN 'reply'
               ELSE 'text'
             END AS label,
             count(*) AS total
      FROM chats.message
      GROUP BY 1
      """;

  private static final String ATTACHMENTS_SQL =
      "SELECT count(*) AS total FROM chats.file_metadata WHERE type = 'ATTACHMENT'";

  private static final String ATTACHMENT_BYTES_SQL =
      "SELECT coalesce(sum(original_size::bigint), 0) AS total"
          + " FROM chats.file_metadata WHERE type = 'ATTACHMENT'";

  private static final String MEETINGS_BY_TYPE_SQL =
      "SELECT meeting_type AS label, count(*) AS total FROM chats.meeting GROUP BY meeting_type";

  private final Database db;

  @Inject
  public EbeanUsageStatsRepository(Database db) {
    this.db = db;
  }

  @Override
  @Transactional(readOnly = true)
  public Map<String, Long> countRoomsByType() {
    return groupedCount(ROOMS_BY_TYPE_SQL);
  }

  @Override
  @Transactional(readOnly = true)
  public Map<String, Long> countMembershipsByRoomType() {
    return groupedCount(MEMBERSHIPS_BY_ROOM_TYPE_SQL);
  }

  @Override
  @Transactional(readOnly = true)
  public long countMemberUsers() {
    return total(db.sqlQuery(MEMBER_USERS_SQL).findOne());
  }

  @Override
  @Transactional(readOnly = true)
  public long countDistinctSendersWithin(Duration window) {
    return total(
        db.sqlQuery(DISTINCT_SENDERS_SQL).setParameter("seconds", window.toSeconds()).findOne());
  }

  @Override
  @Transactional(readOnly = true)
  public Map<String, Long> countMessagesByKind() {
    return groupedCount(MESSAGES_BY_KIND_SQL);
  }

  @Override
  @Transactional(readOnly = true)
  public long countAttachments() {
    return total(db.sqlQuery(ATTACHMENTS_SQL).findOne());
  }

  @Override
  @Transactional(readOnly = true)
  public long sumAttachmentBytes() {
    return total(db.sqlQuery(ATTACHMENT_BYTES_SQL).findOne());
  }

  @Override
  @Transactional(readOnly = true)
  public Map<String, Long> countMeetingsByType() {
    return groupedCount(MEETINGS_BY_TYPE_SQL);
  }

  private Map<String, Long> groupedCount(String sql) {
    List<SqlRow> rows = db.sqlQuery(sql).findList();
    Map<String, Long> counts = new HashMap<>();
    rows.forEach(row -> counts.put(row.getString("label"), row.getLong("total")));
    return counts;
  }

  private static long total(SqlRow row) {
    return row == null ? 0 : row.getLong("total");
  }
}
