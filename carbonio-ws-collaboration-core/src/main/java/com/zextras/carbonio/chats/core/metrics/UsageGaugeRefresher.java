// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.metrics;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Singleton
public class UsageGaugeRefresher implements UsageGauges {

  public static final String NAME_PREFIX = "carbonio.usage.";
  public static final String REFRESH_ERRORS = "carbonio.usage.refresh.errors";
  public static final String REFRESH_LAST_SUCCESS = "carbonio.usage.refresh.last.success.timestamp";
  public static final String METRIC_TAG = "metric";

  static final Duration RETRY_UNTIL_FIRST_SUCCESS = Duration.ofSeconds(30);
  static final Duration MIN_REFRESH = Duration.ofSeconds(1);
  static final Duration STOP_TIMEOUT = Duration.ofSeconds(5);

  private static final String RESERVED_PREFIX = "carbonio.usage.refresh.";
  private static final Pattern NAME =
      Pattern.compile("carbonio\\.usage\\.[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
  private static final Pattern LABEL = Pattern.compile("[a-z][a-z0-9_]*");
  private static final Set<String> FORBIDDEN_LABELS =
      Set.of(
          "id",
          "uuid",
          "name",
          "email",
          "user",
          "username",
          "account",
          "account_id",
          "domain",
          "host",
          "hostname",
          "ip",
          "node",
          "path",
          "service",
          "metric");

  private final MeterRegistry registry;
  private final UsageRefreshInterval refreshInterval;
  private final ScheduledExecutorService executor;
  private final boolean ownsExecutor;
  private final Clock clock;
  private final List<Definition> definitions = new CopyOnWriteArrayList<>();
  private final Set<String> names = new HashSet<>();
  private boolean started;
  private volatile boolean stopped;
  private volatile ScheduledFuture<?> pending;
  private Duration lastValidRefresh = UsageRefreshInterval.DEFAULT;
  private Duration retryDelay;
  private long lastFullRunMillis;

  @Inject
  public UsageGaugeRefresher(
      MeterRegistry registry,
      UsageRefreshInterval refreshInterval,
      Set<UsageMetrics> usageMetrics,
      Clock clock) {
    this(
        registry,
        refreshInterval,
        usageMetrics,
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("carbonio-usage-metrics").daemon().factory()),
        clock,
        true);
  }

  UsageGaugeRefresher(
      MeterRegistry registry,
      UsageRefreshInterval refreshInterval,
      Set<UsageMetrics> usageMetrics,
      ScheduledExecutorService executor,
      Clock clock,
      boolean ownsExecutor) {
    this.registry = registry;
    this.refreshInterval = refreshInterval;
    this.executor = executor;
    this.clock = clock;
    this.ownsExecutor = ownsExecutor;
    usageMetrics.forEach(metrics -> metrics.define(this));
  }

  public synchronized void start() {
    if (started || stopped) {
      return;
    }
    started = true;
    if (definitions.isEmpty()) {
      return;
    }
    schedule(Duration.ZERO);
  }

  public synchronized void stop() {
    stopped = true;
    ScheduledFuture<?> next = pending;
    if (next != null) {
      next.cancel(false);
    }
    if (!ownsExecutor) {
      return;
    }
    executor.shutdown();
    try {
      if (!executor.awaitTermination(STOP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
        executor.shutdownNow();
      }
    } catch (InterruptedException e) {
      executor.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }

  void refreshAll() {
    definitions.forEach(Definition::refresh);
  }

  @Override
  public GaugeBuilder gauge(String name) {
    return new GaugeSpec(name);
  }

  @Override
  public MultiGaugeBuilder multiGauge(String name) {
    return new MultiGaugeSpec(name);
  }

  private static boolean isValidRefresh(Duration refresh) {
    return refresh != null && refresh.compareTo(MIN_REFRESH) >= 0;
  }

  private Duration currentRefresh() {
    Duration refresh;
    try {
      refresh = refreshInterval.get();
    } catch (RuntimeException e) {
      ChatsLogger.warn(
          "Usage refresh interval not readable, keeping " + lastValidRefresh + ": " + e);
      return lastValidRefresh;
    }
    if (!isValidRefresh(refresh)) {
      ChatsLogger.warn(
          "Usage refresh interval must be at least "
              + MIN_REFRESH
              + ", keeping "
              + lastValidRefresh
              + ": "
              + refresh);
      return lastValidRefresh;
    }
    lastValidRefresh = refresh;
    return refresh;
  }

  private static String validName(String name) {
    if (name == null || !NAME.matcher(name).matches() || name.startsWith(RESERVED_PREFIX)) {
      throw new IllegalArgumentException(
          "usage gauge name must be lower case, start with "
              + NAME_PREFIX
              + " and not with "
              + RESERVED_PREFIX
              + ": "
              + name);
    }
    return name;
  }

  private static String validLabel(String label) {
    if (label == null || !LABEL.matcher(label).matches() || FORBIDDEN_LABELS.contains(label)) {
      throw new IllegalArgumentException(
          "label must match [a-z][a-z0-9_]* and be a low-cardinality dimension (not one of "
              + FORBIDDEN_LABELS
              + "): "
              + label);
    }
    return label;
  }

  private synchronized String claim(String name) {
    if (started) {
      throw new IllegalStateException("usage gauges must be defined before start");
    }
    if (!names.add(validName(name))) {
      throw new IllegalArgumentException("usage gauge already defined: " + name);
    }
    return name;
  }

  private void add(Definition definition) {
    definitions.add(definition);
  }

  private void schedule(Duration delay) {
    if (stopped) {
      return;
    }
    try {
      ScheduledFuture<?> next =
          executor.schedule(this::runJob, delay.toMillis(), TimeUnit.MILLISECONDS);
      pending = next;
      if (stopped) {
        next.cancel(false);
      }
    } catch (RejectedExecutionException e) {
      stopped = true;
    }
  }

  private void runJob() {
    if (stopped) {
      return;
    }
    Duration refresh = lastValidRefresh;
    try {
      refresh = currentRefresh();
      long now = clock.millis();
      boolean allSucceeded = definitions.stream().allMatch(definition -> definition.succeeded);
      boolean full =
          allSucceeded || lastFullRunMillis == 0 || now - lastFullRunMillis >= refresh.toMillis();
      if (full) {
        lastFullRunMillis = now;
      }
      for (Definition definition : definitions) {
        if (full || !definition.succeeded) {
          definition.refresh();
        }
      }
    } finally {
      schedule(nextDelay(refresh));
    }
  }

  private Duration nextDelay(Duration refresh) {
    if (definitions.stream().allMatch(definition -> definition.succeeded)) {
      retryDelay = null;
      return refresh;
    }
    retryDelay = retryDelay == null ? RETRY_UNTIL_FIRST_SUCCESS : retryDelay.multipliedBy(2);
    if (retryDelay.compareTo(refresh) > 0) {
      retryDelay = refresh;
    }
    return retryDelay;
  }

  private final class GaugeSpec implements GaugeBuilder {
    private final String name;
    private String description;
    private String baseUnit;

    GaugeSpec(String name) {
      this.name = name;
    }

    @Override
    public GaugeBuilder description(String description) {
      this.description = description;
      return this;
    }

    @Override
    public GaugeBuilder baseUnit(String baseUnit) {
      this.baseUnit = baseUnit;
      return this;
    }

    @Override
    public void value(Supplier<? extends Number> supplier) {
      Objects.requireNonNull(supplier, "supplier");
      add(new SingleGauge(claim(name), description, baseUnit, supplier));
    }
  }

  private final class MultiGaugeSpec implements MultiGaugeBuilder {
    private final String name;
    private String description;
    private String baseUnit;
    private Set<String> tagKeys;

    MultiGaugeSpec(String name) {
      this.name = name;
    }

    @Override
    public MultiGaugeBuilder description(String description) {
      this.description = description;
      return this;
    }

    @Override
    public MultiGaugeBuilder baseUnit(String baseUnit) {
      this.baseUnit = baseUnit;
      return this;
    }

    @Override
    public MultiGaugeBuilder tagKeys(String... keys) {
      if (keys == null || keys.length == 0) {
        throw new IllegalArgumentException("tag keys must not be empty");
      }
      Set<String> distinct = new LinkedHashSet<>();
      for (String key : keys) {
        if (!distinct.add(validLabel(key))) {
          throw new IllegalArgumentException("tag keys must be distinct: " + List.of(keys));
        }
      }
      this.tagKeys = distinct;
      return this;
    }

    @Override
    public void rows(Supplier<? extends Map<Tags, ? extends Number>> supplier) {
      Objects.requireNonNull(supplier, "supplier");
      if (tagKeys == null) {
        throw new IllegalStateException("tagKeys must be declared before rows: " + name);
      }
      add(new RowsGauge(claim(name), description, baseUnit, tagKeys, supplier));
    }
  }

  private abstract class Definition {
    final String name;
    private final AtomicLong errors = new AtomicLong();
    private final TimestampCell lastSuccess = new TimestampCell();
    volatile boolean succeeded;

    Definition(String name) {
      this.name = name;
      Tags tags = Tags.of(METRIC_TAG, name);
      FunctionCounter.builder(REFRESH_ERRORS, errors, AtomicLong::doubleValue)
          .description("Failed refreshes of a usage gauge; its last value is kept")
          .tags(tags)
          .register(registry);
      Gauge.builder(REFRESH_LAST_SUCCESS, lastSuccess, cell -> cell.seconds)
          .description("Unix time of the last successful refresh of a usage gauge")
          .tags(tags)
          .baseUnit("seconds")
          .strongReference(true)
          .register(registry);
    }

    abstract void compute();

    synchronized void refresh() {
      try {
        compute();
        lastSuccess.seconds = clock.millis() / 1000.0;
        succeeded = true;
      } catch (Throwable t) {
        errors.incrementAndGet();
        String message = "Refresh of usage gauge " + name + " failed, keeping the last value";
        if (t instanceof VirtualMachineError) {
          ChatsLogger.error(message, t);
        } else {
          ChatsLogger.warn(message, t);
        }
      }
    }
  }

  private final class SingleGauge extends Definition {
    private final String description;
    private final String baseUnit;
    private final Supplier<? extends Number> supplier;
    private final ValueCell cell = new ValueCell();
    private boolean registered;

    SingleGauge(
        String name, String description, String baseUnit, Supplier<? extends Number> supplier) {
      super(name);
      this.description = description;
      this.baseUnit = baseUnit;
      this.supplier = supplier;
    }

    @Override
    void compute() {
      cell.value = finite(supplier.get());
      if (!registered) {
        Gauge.builder(name, cell, c -> c.value)
            .description(description)
            .baseUnit(baseUnit)
            .strongReference(true)
            .register(registry);
        registered = true;
      }
    }
  }

  private final class RowsGauge extends Definition {
    private final Set<String> tagKeys;
    private final String description;
    private final String baseUnit;
    private final Supplier<? extends Map<Tags, ? extends Number>> supplier;
    private final Map<Tags, ValueCell> cells = new LinkedHashMap<>();
    private final Map<Tags, Gauge> gauges = new LinkedHashMap<>();

    RowsGauge(
        String name,
        String description,
        String baseUnit,
        Set<String> tagKeys,
        Supplier<? extends Map<Tags, ? extends Number>> supplier) {
      super(name);
      this.description = description;
      this.baseUnit = baseUnit;
      this.tagKeys = tagKeys;
      this.supplier = supplier;
    }

    @Override
    void compute() {
      Map<Tags, ? extends Number> values = supplier.get();
      if (values == null) {
        throw new IllegalStateException("supplier returned null");
      }
      Map<Tags, Double> checked = new LinkedHashMap<>();
      for (Map.Entry<Tags, ? extends Number> entry : values.entrySet()) {
        checkTags(entry.getKey());
        checked.put(entry.getKey(), finite(entry.getValue()));
      }
      checked.forEach(
          (tags, value) -> {
            ValueCell cell = cells.computeIfAbsent(tags, key -> new ValueCell());
            cell.value = value;
            gauges.computeIfAbsent(tags, key -> register(key, cell));
          });
      cells.keySet().removeIf(tags -> !checked.containsKey(tags));
      gauges
          .entrySet()
          .removeIf(
              entry -> {
                if (checked.containsKey(entry.getKey())) {
                  return false;
                }
                registry.remove(entry.getValue());
                return true;
              });
    }

    private Gauge register(Tags tags, ValueCell cell) {
      return Gauge.builder(name, cell, c -> c.value)
          .description(description)
          .baseUnit(baseUnit)
          .tags(tags)
          .strongReference(true)
          .register(registry);
    }

    private void checkTags(Tags tags) {
      if (tags == null) {
        throw new IllegalStateException("null row key");
      }
      Set<String> keys = new HashSet<>();
      tags.forEach(
          tag -> {
            keys.add(tag.getKey());
            if (tag.getValue() == null || tag.getValue().isBlank()) {
              throw new IllegalStateException("blank value for tag " + tag.getKey());
            }
          });
      if (!keys.equals(tagKeys)) {
        throw new IllegalStateException("expected exactly the tag keys " + tagKeys + ": " + tags);
      }
    }
  }

  private static Double finite(Number number) {
    if (number == null) {
      throw new IllegalStateException("supplier returned null");
    }
    double value = number.doubleValue();
    if (!Double.isFinite(value)) {
      throw new IllegalStateException("supplier returned a non finite value: " + value);
    }
    return value;
  }

  private static final class ValueCell {
    volatile double value;
  }

  private static final class TimestampCell {
    volatile double seconds;
  }
}
