// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.zextras.carbonio.chats.core.data.type.RoomType;
import com.zextras.carbonio.chats.core.metrics.ChatsMetrics;
import com.zextras.carbonio.chats.it.annotations.ApiIntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.composite.CompositeMeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@ApiIntegrationTest
class MetricsWiringIT {

  private final MeterRegistry meterRegistry;
  private final ChatsMetrics chatsMetrics;

  public MetricsWiringIT(MeterRegistry meterRegistry, ChatsMetrics chatsMetrics) {
    this.meterRegistry = meterRegistry;
    this.chatsMetrics = chatsMetrics;
  }

  @Test
  @DisplayName("Without extra bindings the registry is an empty composite")
  void defaultWiring() {
    assertInstanceOf(CompositeMeterRegistry.class, meterRegistry);
    assertEquals(0, ((CompositeMeterRegistry) meterRegistry).getRegistries().size());
  }

  @Test
  @DisplayName("The counters on the shared registry count once a child registry is attached")
  void metersAreRegistered() {
    CompositeMeterRegistry composite = (CompositeMeterRegistry) meterRegistry;
    SimpleMeterRegistry child = new SimpleMeterRegistry();
    composite.add(child);
    try {
      chatsMetrics.roomCreated(RoomType.GROUP);

      assertEquals(
          1.0, child.get("carbonio.wsc.room.creations").tag("type", "group").counter().count());
      assertEquals(0.0, child.get("carbonio.wsc.websocket.sessions").gauge().value());
    } finally {
      composite.remove(child);
    }
  }
}
