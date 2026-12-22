// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.metrics;

import com.google.inject.AbstractModule;
import com.google.inject.Provides;
import com.google.inject.Singleton;
import com.google.inject.multibindings.Multibinder;
import com.google.inject.multibindings.OptionalBinder;
import com.zextras.carbonio.chats.core.repository.UsageStatsRepository;
import com.zextras.carbonio.chats.core.repository.impl.EbeanUsageStatsRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.composite.CompositeMeterRegistry;
import java.util.Set;

public class MetricsModule extends AbstractModule {

  @Override
  protected void configure() {
    Multibinder.newSetBinder(binder(), MeterRegistry.class);
    Multibinder.newSetBinder(binder(), UsageMetrics.class).addBinding().to(ChatsUsageGauges.class);
    OptionalBinder.newOptionalBinder(binder(), UsageRefreshInterval.class)
        .setDefault()
        .toInstance(() -> UsageRefreshInterval.DEFAULT);

    bind(UsageStatsRepository.class).to(EbeanUsageStatsRepository.class);
    bind(ChatsUsageGauges.class);
    bind(ChatsMetrics.class);
    bind(UsageGaugeRefresher.class);
  }

  @Singleton
  @Provides
  MeterRegistry getMeterRegistry(Set<MeterRegistry> children) {
    CompositeMeterRegistry composite = new CompositeMeterRegistry();
    children.forEach(composite::add);
    return composite;
  }
}
