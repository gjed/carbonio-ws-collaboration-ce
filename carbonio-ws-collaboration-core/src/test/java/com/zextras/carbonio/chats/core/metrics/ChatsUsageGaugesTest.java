// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.repository.UsageStatsRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@UnitTest
class ChatsUsageGaugesTest {

  private UsageStatsRepository repository;
  private MeterRegistry registry;
  private UsageGaugeRefresher refresher;

  @BeforeEach
  void setUp() {
    repository = mock(UsageStatsRepository.class);
    registry = new SimpleMeterRegistry();
    refresher =
        new UsageGaugeRefresher(
            registry,
            () -> Duration.ofHours(1),
            Set.of(new ChatsUsageGauges(repository)),
            mock(java.util.concurrent.ScheduledExecutorService.class),
            Clock.systemUTC(),
            false);
  }

  private double value(String name, String tag, String value) {
    return registry.get(name).tag(tag, value).gauge().value();
  }

  @Test
  void definesTheEightUsageGaugesUnderTheReservedPrefix() {
    when(repository.countRoomsByType()).thenReturn(Map.of());
    when(repository.countMembershipsByRoomType()).thenReturn(Map.of());
    when(repository.countMessagesByKind()).thenReturn(Map.of());
    when(repository.countMeetingsByType()).thenReturn(Map.of());

    refresher.refreshAll();

    for (String name :
        new String[] {
          "carbonio.usage.wsc.rooms",
          "carbonio.usage.wsc.memberships",
          "carbonio.usage.wsc.member.users",
          "carbonio.usage.wsc.active.users.last30d",
          "carbonio.usage.wsc.messages",
          "carbonio.usage.wsc.attachments",
          "carbonio.usage.wsc.attachments.bytes",
          "carbonio.usage.wsc.meetings"
        }) {
      assertEquals(false, registry.find(name).meters().isEmpty(), name);
    }
    assertEquals(
        "bytes",
        registry.get("carbonio.usage.wsc.attachments.bytes").gauge().getId().getBaseUnit());
  }

  @Test
  void roomsMembershipsAndMeetingsAreZeroFilledForEveryType() {
    when(repository.countRoomsByType()).thenReturn(Map.of("GROUP", 4L, "ONE_TO_ONE", 9L));
    when(repository.countMembershipsByRoomType()).thenReturn(Map.of("GROUP", 12L));
    when(repository.countMessagesByKind()).thenReturn(Map.of());
    when(repository.countMeetingsByType()).thenReturn(Map.of("SCHEDULED", 2L));

    refresher.refreshAll();

    assertEquals(4.0, value("carbonio.usage.wsc.rooms", "type", "group"));
    assertEquals(9.0, value("carbonio.usage.wsc.rooms", "type", "one_to_one"));
    assertEquals(0.0, value("carbonio.usage.wsc.rooms", "type", "temporary"));
    assertEquals(12.0, value("carbonio.usage.wsc.memberships", "type", "group"));
    assertEquals(0.0, value("carbonio.usage.wsc.memberships", "type", "one_to_one"));
    assertEquals(0.0, value("carbonio.usage.wsc.meetings", "type", "permanent"));
    assertEquals(2.0, value("carbonio.usage.wsc.meetings", "type", "scheduled"));
  }

  @Test
  void messagesAreZeroFilledForEveryKindIncludingDeleted() {
    when(repository.countRoomsByType()).thenReturn(Map.of());
    when(repository.countMembershipsByRoomType()).thenReturn(Map.of());
    when(repository.countMeetingsByType()).thenReturn(Map.of());
    when(repository.countMessagesByKind()).thenReturn(Map.of("text", 100L, "deleted", 7L));

    refresher.refreshAll();

    assertEquals(100.0, value("carbonio.usage.wsc.messages", "kind", "text"));
    assertEquals(7.0, value("carbonio.usage.wsc.messages", "kind", "deleted"));
    for (String kind : new String[] {"reply", "attachment", "forwarded"}) {
      assertEquals(0.0, value("carbonio.usage.wsc.messages", "kind", kind));
    }
  }

  @Test
  void singleValueGaugesReadTheirQuery() {
    when(repository.countMemberUsers()).thenReturn(42L);
    when(repository.countDistinctSendersWithin(any())).thenReturn(17L);
    when(repository.countAttachments()).thenReturn(5L);
    when(repository.sumAttachmentBytes()).thenReturn(123456L);
    when(repository.countRoomsByType()).thenReturn(Map.of());

    refresher.refreshAll();

    assertEquals(42.0, registry.get("carbonio.usage.wsc.member.users").gauge().value());
    assertEquals(17.0, registry.get("carbonio.usage.wsc.active.users.last30d").gauge().value());
    assertEquals(5.0, registry.get("carbonio.usage.wsc.attachments").gauge().value());
    assertEquals(123456.0, registry.get("carbonio.usage.wsc.attachments.bytes").gauge().value());
    verify(repository).countDistinctSendersWithin(Duration.ofDays(30));
  }

  @Test
  void aFailingQueryKeepsTheOthersAndCountsTheError() {
    when(repository.countMemberUsers()).thenThrow(new IllegalStateException("db down"));
    when(repository.countAttachments()).thenReturn(5L);

    refresher.refreshAll();

    assertNull(registry.find("carbonio.usage.wsc.member.users").gauge());
    assertEquals(5.0, registry.get("carbonio.usage.wsc.attachments").gauge().value());
    assertEquals(
        1.0,
        registry
            .get(UsageGaugeRefresher.REFRESH_ERRORS)
            .tag(UsageGaugeRefresher.METRIC_TAG, "carbonio.usage.wsc.member.users")
            .functionCounter()
            .count());
  }
}
