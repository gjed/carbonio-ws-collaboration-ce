// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.metrics;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.data.type.RoomType;
import com.zextras.carbonio.chats.core.repository.UsageStatsRepository;
import io.micrometer.core.instrument.Tags;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

@Singleton
public class ChatsUsageGauges implements UsageMetrics {

  static final String ROOMS = "carbonio.usage.wsc.rooms";
  static final String MEMBERSHIPS = "carbonio.usage.wsc.memberships";
  static final String MEMBER_USERS = "carbonio.usage.wsc.member.users";
  static final String ACTIVE_USERS = "carbonio.usage.wsc.active.users.last30d";
  static final String MESSAGES = "carbonio.usage.wsc.messages";
  static final String ATTACHMENTS = "carbonio.usage.wsc.attachments";
  static final String ATTACHMENTS_BYTES = "carbonio.usage.wsc.attachments.bytes";
  static final String MEETINGS = "carbonio.usage.wsc.meetings";

  static final Duration ACTIVE_USERS_WINDOW = Duration.ofDays(30);
  static final String DELETED_KIND = "deleted";

  private final UsageStatsRepository repository;

  @Inject
  public ChatsUsageGauges(UsageStatsRepository repository) {
    this.repository = repository;
  }

  @Override
  public void define(UsageGauges gauges) {
    gauges
        .multiGauge(ROOMS)
        .description("Rooms stored, by type; temporary rooms persist after their meeting")
        .tagKeys("type")
        .rows(() -> rows("type", RoomType.class, repository::countRoomsByType));
    gauges
        .multiGauge(MEMBERSHIPS)
        .description("Room memberships, by room type; guests included")
        .tagKeys("type")
        .rows(() -> rows("type", RoomType.class, repository::countMembershipsByRoomType));
    gauges
        .gauge(MEMBER_USERS)
        .description("Distinct non-guest users that belong to at least one room")
        .value(repository::countMemberUsers);
    gauges
        .gauge(ACTIVE_USERS)
        .description(
            "Distinct users that sent at least one message in the last 30 days, guests included")
        .value(() -> repository.countDistinctSendersWithin(ACTIVE_USERS_WINDOW));
    gauges
        .multiGauge(MESSAGES)
        .description(
            "Messages stored, by exclusive kind with precedence deleted, forwarded, attachment,"
                + " reply, text; imported history included, decreases when rooms are deleted")
        .tagKeys("kind")
        .rows(this::messageRows);
    gauges
        .gauge(ATTACHMENTS)
        .description("Attachment files stored; room pictures excluded")
        .value(repository::countAttachments);
    gauges
        .gauge(ATTACHMENTS_BYTES)
        .description("Declared size of the attachment files stored")
        .baseUnit("bytes")
        .value(repository::sumAttachmentBytes);
    gauges
        .multiGauge(MEETINGS)
        .description("Meeting objects stored, by type; one per room that ever had a meeting")
        .tagKeys("type")
        .rows(() -> rows("type", MeetingType.class, repository::countMeetingsByType));
  }

  private Map<Tags, Number> messageRows() {
    Map<String, Long> counts = repository.countMessagesByKind();
    Map<Tags, Number> rows = new LinkedHashMap<>();
    for (MessageKind kind : MessageKind.values()) {
      String label = ChatsMetrics.label(kind);
      rows.put(Tags.of("kind", label), counts.getOrDefault(label, 0L));
    }
    rows.put(Tags.of("kind", DELETED_KIND), counts.getOrDefault(DELETED_KIND, 0L));
    return rows;
  }

  private static <E extends Enum<E>> Map<Tags, Number> rows(
      String tag, Class<E> type, Supplier<Map<String, Long>> query) {
    Map<String, Long> counts = query.get();
    Map<Tags, Number> rows = new LinkedHashMap<>();
    for (E value : type.getEnumConstants()) {
      String label = ChatsMetrics.label(value);
      rows.put(Tags.of(tag, label), counts.getOrDefault(value.name(), 0L));
    }
    return rows;
  }
}
