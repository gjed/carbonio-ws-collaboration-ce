// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.metrics;

import io.micrometer.core.instrument.Tags;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Declares usage gauges. Suppliers run on a background schedule, never on a scrape; the last
 * successful value is what a scrape reads. Names must start with {@code carbonio.usage.}.
 */
public interface UsageGauges {

  GaugeBuilder gauge(String name);

  MultiGaugeBuilder multiGauge(String name);

  interface GaugeBuilder {

    GaugeBuilder description(String description);

    GaugeBuilder baseUnit(String baseUnit);

    void value(Supplier<? extends Number> supplier);
  }

  interface MultiGaugeBuilder {

    MultiGaugeBuilder description(String description);

    MultiGaugeBuilder baseUnit(String baseUnit);

    MultiGaugeBuilder tagKeys(String... tagKeys);

    void rows(Supplier<? extends Map<Tags, ? extends Number>> supplier);
  }
}
