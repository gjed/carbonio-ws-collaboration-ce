// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.zextras.carbonio.chats.core.data.type.RoomType;
import com.zextras.carbonio.chats.core.metrics.ChatsMetrics;
import com.zextras.carbonio.chats.core.metrics.UsageGaugeRefresher;
import com.zextras.carbonio.chats.core.metrics.UsageRefreshInterval;
import com.zextras.carbonio.chats.it.annotations.ApiIntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.composite.CompositeMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@ApiIntegrationTest
class MetricsWiringIT {

  private final MeterRegistry meterRegistry;
  private final ChatsMetrics chatsMetrics;
  private final UsageGaugeRefresher usageGaugeRefresher;
  private final UsageRefreshInterval usageRefreshInterval;

  public MetricsWiringIT(
      MeterRegistry meterRegistry,
      ChatsMetrics chatsMetrics,
      UsageGaugeRefresher usageGaugeRefresher,
      UsageRefreshInterval usageRefreshInterval) {
    this.meterRegistry = meterRegistry;
    this.chatsMetrics = chatsMetrics;
    this.usageGaugeRefresher = usageGaugeRefresher;
    this.usageRefreshInterval = usageRefreshInterval;
  }

  @Test
  @DisplayName("Without extra bindings the registry is an empty composite and the interval is 1 h")
  void defaultWiring() {
    assertInstanceOf(CompositeMeterRegistry.class, meterRegistry);
    assertEquals(0, ((CompositeMeterRegistry) meterRegistry).getRegistries().size());
    assertEquals(Duration.ofHours(1), usageRefreshInterval.get());
  }

  @Test
  @DisplayName("The meters are registered on the shared registry and counting needs no exporter")
  void metersAreRegistered() {
    chatsMetrics.roomCreated(RoomType.GROUP);

    assertEquals(
        0.0,
        meterRegistry
            .get("carbonio.usage.refresh.errors")
            .tag("metric", "carbonio.usage.wsc.rooms")
            .functionCounter()
            .count());
    assertEquals(0.0, meterRegistry.get("carbonio.wsc.websocket.sessions").gauge().value());
    usageGaugeRefresher.stop();
  }
}
