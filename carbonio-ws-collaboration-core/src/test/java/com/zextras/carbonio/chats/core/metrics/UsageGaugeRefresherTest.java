// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.carbonio.chats.core.annotations.UnitTest;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.composite.CompositeMeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@UnitTest
class UsageGaugeRefresherTest {

  private static final String NAME = "carbonio.usage.test.items";
  private static final Duration REFRESH = Duration.ofMinutes(15);

  private final MeterRegistry registry = new SimpleMeterRegistry();
  private final ManualExecutor executor = new ManualExecutor();
  private final AtomicReference<Instant> now = new AtomicReference<>(Instant.ofEpochSecond(1_000));
  private final Clock clock =
      new Clock() {
        @Override
        public ZoneOffset getZone() {
          return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
          return this;
        }

        @Override
        public Instant instant() {
          return now.get();
        }
      };
  private final AtomicReference<Duration> interval = new AtomicReference<>(REFRESH);
  private UsageGaugeRefresher engine;

  @BeforeEach
  void setUp() {
    engine = newEngine(registry, executor);
  }

  private UsageGaugeRefresher newEngine(MeterRegistry meterRegistry, ManualExecutor manual) {
    return newEngine(meterRegistry, manual, REFRESH);
  }

  private UsageGaugeRefresher newEngine(
      MeterRegistry meterRegistry, ManualExecutor manual, Duration refresh) {
    interval.set(refresh);
    return new UsageGaugeRefresher(meterRegistry, interval::get, Set.of(), manual, clock, false);
  }

  private static UsageGaugeRefresher newReal(MeterRegistry meterRegistry, Duration refresh) {
    return new UsageGaugeRefresher(meterRegistry, () -> refresh, Set.of(), Clock.systemUTC());
  }

  private Gauge valueGauge() {
    return registry.find(NAME).gauge();
  }

  private double timestamp() {
    return registry
        .get(UsageGaugeRefresher.REFRESH_LAST_SUCCESS)
        .tag(UsageGaugeRefresher.METRIC_TAG, NAME)
        .gauge()
        .value();
  }

  private double errors() {
    return registry
        .get(UsageGaugeRefresher.REFRESH_ERRORS)
        .tag(UsageGaugeRefresher.METRIC_TAG, NAME)
        .functionCounter()
        .count();
  }

  @Test
  void scrapeNeverRunsTheSupplier() {
    AtomicInteger calls = new AtomicInteger();
    engine
        .gauge(NAME)
        .value(
            () -> {
              calls.incrementAndGet();
              return 7;
            });
    engine.start();
    executor.runNext();

    for (int i = 0; i < 5; i++) {
      assertEquals(7.0, valueGauge().value());
    }

    assertEquals(1, calls.get());
  }

  @Test
  void valueIsAbsentUntilFirstComputationAndTimestampIsZero() {
    engine.gauge(NAME).value(() -> 7);
    engine.start();

    assertNull(valueGauge());
    assertEquals(0.0, timestamp());
    assertEquals(0.0, errors());
  }

  @Test
  void failedFirstComputationStaysAbsentCountsTheErrorAndRetriesSooner() {
    AtomicReference<Boolean> fail = new AtomicReference<>(true);
    engine
        .gauge(NAME)
        .value(
            () -> {
              if (fail.get()) {
                throw new IllegalStateException("db down");
              }
              return 3;
            });
    engine.start();
    executor.runNext();

    assertNull(valueGauge());
    assertEquals(1.0, errors());
    assertEquals(
        UsageGaugeRefresher.RETRY_UNTIL_FIRST_SUCCESS.toMillis(), executor.nextDelayMillis());

    fail.set(false);
    executor.runNext();

    assertEquals(3.0, valueGauge().value());
    assertEquals(REFRESH.toMillis(), executor.nextDelayMillis());
  }

  @Test
  void retriesBeforeTheFirstSuccessBackOffExponentiallyUpToTheRefreshInterval() {
    AtomicReference<Boolean> fail = new AtomicReference<>(true);
    engine = newEngine(registry, executor, Duration.ofSeconds(200));
    engine
        .gauge(NAME)
        .value(
            () -> {
              if (fail.get()) {
                throw new IllegalStateException("db down");
              }
              return 1;
            });
    engine.start();

    for (long expected : new long[] {30_000, 60_000, 120_000, 200_000, 200_000}) {
      executor.runNext();
      assertEquals(expected, executor.nextDelayMillis());
    }

    fail.set(false);
    executor.runNext();
    assertEquals(200_000, executor.nextDelayMillis());
    assertEquals(1.0, valueGauge().value());
  }

  @Test
  void refreshIntervalBelowTheRetryDelayCapsTheRetriesWhenFailing() {
    engine = newEngine(registry, executor, Duration.ofSeconds(10));
    engine
        .gauge(NAME)
        .value(
            () -> {
              throw new IllegalStateException("db down");
            });
    engine.start();

    for (int i = 0; i < 3; i++) {
      executor.runNext();
      assertEquals(10_000, executor.nextDelayMillis());
    }
  }

  @Test
  void failureKeepsLastValueAndTimestampAndCountsErrors() {
    AtomicInteger calls = new AtomicInteger();
    engine
        .gauge(NAME)
        .value(
            () -> {
              if (calls.incrementAndGet() == 2) {
                throw new IllegalStateException("boom");
              }
              return calls.get() == 1 ? 5 : 9;
            });
    engine.start();
    executor.runNext();
    assertEquals(5.0, valueGauge().value());
    assertEquals(1_000.0, timestamp());

    now.set(Instant.ofEpochSecond(2_000));
    executor.runNext();
    assertEquals(5.0, valueGauge().value());
    assertEquals(1_000.0, timestamp());
    assertEquals(1.0, errors());

    now.set(Instant.ofEpochSecond(3_000));
    executor.runNext();
    assertEquals(9.0, valueGauge().value());
    assertEquals(3_000.0, timestamp());
    assertEquals(1.0, errors());
  }

  @Test
  void nonFiniteOrNullResultCountsAsFailureAndKeepsLastValue() {
    AtomicReference<Number> result = new AtomicReference<>(4);
    engine.gauge(NAME).value(result::get);
    engine.start();
    executor.runNext();

    result.set(Double.NaN);
    executor.runNext();
    result.set(null);
    executor.runNext();

    assertEquals(4.0, valueGauge().value());
    assertEquals(2.0, errors());
  }

  @Test
  void valuesSurviveGarbageCollectionWhenNothingElseReferencesTheEngine() {
    MeterRegistry shortLived = new SimpleMeterRegistry();
    defineAndRefresh(shortLived);

    for (int i = 0; i < 5; i++) {
      System.gc();
    }

    assertEquals(11.0, shortLived.get(NAME).gauge().value());
    assertEquals(2.0, shortLived.get(NAME + ".by").tag("kind", "a").gauge().value());
  }

  @Test
  void errorsBeforeAChildRegistryIsAttachedAreNotLost() {
    CompositeMeterRegistry composite = new CompositeMeterRegistry();
    UsageGaugeRefresher local = newEngine(composite, executor);
    local
        .gauge(NAME)
        .value(
            () -> {
              throw new IllegalStateException("boom");
            });
    local.refreshAll();

    MeterRegistry child = new SimpleMeterRegistry();
    composite.add(child);

    assertEquals(
        1.0,
        child
            .get(UsageGaugeRefresher.REFRESH_ERRORS)
            .tag(UsageGaugeRefresher.METRIC_TAG, NAME)
            .functionCounter()
            .count());
  }

  private void defineAndRefresh(MeterRegistry target) {
    UsageGaugeRefresher local = newEngine(target, new ManualExecutor());
    local.gauge(NAME).value(() -> 11);
    local.multiGauge(NAME + ".by").tagKeys("kind").rows(() -> Map.of(Tags.of("kind", "a"), 2));
    local.refreshAll();
  }

  @Test
  void stopHaltsRescheduling() {
    engine.gauge(NAME).value(() -> 1);
    engine.start();
    executor.runNext();
    assertEquals(1, executor.pending());

    engine.stop();
    executor.runNext();

    assertEquals(0, executor.pending());
  }

  @Test
  void definingAGaugeAfterStartIsRejectedWithoutRegisteringAnything() {
    engine.gauge(NAME).value(() -> 1);
    engine.start();

    IllegalStateException gauge =
        assertThrows(IllegalStateException.class, () -> engine.gauge(NAME + ".b").value(() -> 2));
    assertThrows(
        IllegalStateException.class,
        () ->
            engine
                .multiGauge(NAME + ".c")
                .tagKeys("kind")
                .rows(() -> Map.of(Tags.of("kind", "a"), 3)));

    assertEquals("usage gauges must be defined before start", gauge.getMessage());
    assertNull(registry.find(NAME + ".b").gauge());
    assertEquals(1, executor.pending());
  }

  @Test
  void startWithoutGaugesSchedulesNothing() {
    engine.start();

    assertEquals(0, executor.pending());
  }

  @Test
  void aGaugeThatNeverSucceedsDoesNotStarveTheHealthyOnes() {
    AtomicInteger healthy = new AtomicInteger();
    AtomicInteger broken = new AtomicInteger();
    engine = newEngine(registry, executor, Duration.ofSeconds(100));
    engine.gauge(NAME).value(healthy::incrementAndGet);
    engine
        .gauge(NAME + ".b")
        .value(
            () -> {
              broken.incrementAndGet();
              throw new IllegalStateException("db down");
            });
    engine.start();

    executor.runNext();
    assertEquals(1, healthy.get());
    assertEquals(1, broken.get());
    assertEquals(30_000, executor.nextDelayMillis());

    now.set(now.get().plusSeconds(30));
    executor.runNext();
    assertEquals(1, healthy.get());
    assertEquals(2, broken.get());
    assertEquals(60_000, executor.nextDelayMillis());

    now.set(now.get().plusSeconds(60));
    executor.runNext();
    assertEquals(1, healthy.get());
    assertEquals(3, broken.get());
    assertEquals(100_000, executor.nextDelayMillis());

    now.set(now.get().plusSeconds(100));
    executor.runNext();
    assertEquals(2, healthy.get());
    assertEquals(4, broken.get());
    assertEquals(100_000, executor.nextDelayMillis());

    now.set(now.get().plusSeconds(100));
    executor.runNext();
    assertEquals(3, healthy.get());
    assertEquals(5, broken.get());
    assertEquals(1, executor.pending());
  }

  @Test
  void startSchedulesOneTaskForAllGauges() {
    engine.gauge(NAME).value(() -> 1);
    engine.gauge(NAME + ".b").value(() -> 2);
    engine.multiGauge(NAME + ".c").tagKeys("kind").rows(() -> Map.of(Tags.of("kind", "a"), 3));
    engine.start();
    engine.start();

    assertEquals(1, executor.pending());
    assertEquals(0, executor.nextDelayMillis());
    executor.runNext();

    assertEquals(1.0, registry.get(NAME).gauge().value());
    assertEquals(2.0, registry.get(NAME + ".b").gauge().value());
    assertEquals(3.0, registry.get(NAME + ".c").tag("kind", "a").gauge().value());
    assertEquals(1, executor.pending());
    assertEquals(REFRESH.toMillis(), executor.nextDelayMillis());
  }

  @Test
  void regularTickRefreshesEveryGauge() {
    AtomicInteger first = new AtomicInteger();
    AtomicInteger second = new AtomicInteger();
    engine.gauge(NAME).value(first::incrementAndGet);
    engine.gauge(NAME + ".b").value(second::incrementAndGet);
    engine.start();

    executor.runNext();
    executor.runNext();
    executor.runNext();

    assertEquals(3, first.get());
    assertEquals(3, second.get());
    assertEquals(1, executor.pending());
    assertEquals(REFRESH.toMillis(), executor.nextDelayMillis());
  }

  @Test
  void retryTickRefreshesOnlyTheGaugesThatNeverSucceeded() {
    AtomicInteger healthy = new AtomicInteger();
    AtomicInteger flaky = new AtomicInteger();
    AtomicReference<Boolean> fail = new AtomicReference<>(true);
    engine.gauge(NAME).value(healthy::incrementAndGet);
    engine
        .gauge(NAME + ".b")
        .value(
            () -> {
              flaky.incrementAndGet();
              if (fail.get()) {
                throw new IllegalStateException("db down");
              }
              return 2;
            });
    engine.start();

    executor.runNext();
    assertEquals(1, healthy.get());
    assertEquals(1, flaky.get());
    assertEquals(1, executor.pending());
    assertEquals(
        UsageGaugeRefresher.RETRY_UNTIL_FIRST_SUCCESS.toMillis(), executor.nextDelayMillis());

    executor.runNext();
    assertEquals(1, healthy.get());
    assertEquals(2, flaky.get());
    assertEquals(60_000, executor.nextDelayMillis());

    fail.set(false);
    executor.runNext();
    assertEquals(1, healthy.get());
    assertEquals(3, flaky.get());
    assertEquals(2.0, registry.get(NAME + ".b").gauge().value());
    assertEquals(REFRESH.toMillis(), executor.nextDelayMillis());

    executor.runNext();
    assertEquals(2, healthy.get());
    assertEquals(4, flaky.get());
    assertEquals(1, executor.pending());
  }

  @Test
  void aFailingGaugeDoesNotStopTheOthersInTheSameJob() {
    engine
        .gauge(NAME)
        .value(
            () -> {
              throw new IllegalStateException("boom");
            });
    engine.gauge(NAME + ".b").value(() -> 5);
    engine.start();
    executor.runNext();

    assertNull(valueGauge());
    assertEquals(5.0, registry.get(NAME + ".b").gauge().value());
    assertEquals(1.0, errors());
  }

  @Test
  void rejectsInvalidNames() {
    for (String bad :
        new String[] {
          null,
          "files.items",
          "carbonio.usage.",
          "carbonio.usage.Items",
          "carbonio.usage.items-total",
          "carbonio.usage.refresh.errors"
        }) {
      assertThrows(
          IllegalArgumentException.class, () -> engine.gauge(bad).value(() -> 1), "name " + bad);
    }
  }

  @Test
  void rejectsDuplicateNames() {
    engine.gauge(NAME).value(() -> 1);

    assertThrows(IllegalArgumentException.class, () -> engine.gauge(NAME).value(() -> 1));
  }

  @Test
  void anInvalidOrUnreadableIntervalKeepsTheLastValidOne() {
    engine.gauge(NAME).value(() -> 1);
    engine.start();
    executor.runNext();
    assertEquals(REFRESH.toMillis(), executor.nextDelayMillis());

    for (Duration bad : new Duration[] {null, Duration.ZERO, Duration.ofMillis(999)}) {
      interval.set(bad);
      now.set(now.get().plus(REFRESH));
      executor.runNext();
      assertEquals(REFRESH.toMillis(), executor.nextDelayMillis(), "interval " + bad);
    }

    ManualExecutor other = new ManualExecutor();
    UsageGaugeRefresher throwing =
        new UsageGaugeRefresher(
            registry,
            () -> {
              throw new IllegalStateException("config down");
            },
            Set.of(),
            other,
            clock,
            false);
    throwing.gauge(NAME + ".t").value(() -> 1);
    throwing.start();
    other.runNext();
    assertEquals(UsageRefreshInterval.DEFAULT.toMillis(), other.nextDelayMillis());
  }

  @Test
  void aChangedIntervalAppliesAtTheNextScheduling() {
    AtomicInteger calls = new AtomicInteger();
    engine.gauge(NAME).value(calls::incrementAndGet);
    engine.start();
    executor.runNext();
    assertEquals(REFRESH.toMillis(), executor.nextDelayMillis());

    interval.set(Duration.ofMinutes(5));
    now.set(now.get().plus(REFRESH));
    executor.runNext();
    assertEquals(Duration.ofMinutes(5).toMillis(), executor.nextDelayMillis());
    assertEquals(2, calls.get());

    interval.set(Duration.ofHours(2));
    now.set(now.get().plus(Duration.ofMinutes(5)));
    executor.runNext();
    assertEquals(Duration.ofHours(2).toMillis(), executor.nextDelayMillis());
    assertEquals(3, calls.get());
  }

  @Test
  void theUsageMetricsAreDefinedByTheConstructor() {
    UsageGaugeRefresher defined =
        new UsageGaugeRefresher(
            registry,
            () -> REFRESH,
            Set.of(gauges -> gauges.gauge(NAME + ".defined").value(() -> 4)),
            executor,
            clock,
            false);
    defined.start();
    executor.runNext();

    assertEquals(4.0, registry.get(NAME + ".defined").gauge().value());
  }

  @Test
  void rejectsHighCardinalityOrMalformedTagKeysWithoutClaimingTheName() {
    for (String bad : new String[] {null, "Kind", "email", "account_id", "host", "service", "9a"}) {
      assertThrows(
          IllegalArgumentException.class,
          () -> engine.multiGauge(NAME).tagKeys("state", bad),
          "tag key " + bad);
    }
    assertThrows(IllegalArgumentException.class, () -> engine.multiGauge(NAME).tagKeys());
    assertThrows(
        IllegalArgumentException.class, () -> engine.multiGauge(NAME).tagKeys("kind", "kind"));
    assertThrows(
        IllegalStateException.class,
        () -> engine.multiGauge(NAME).rows(() -> Map.of(Tags.of("kind", "a"), 1)));

    engine.multiGauge(NAME).tagKeys("kind").rows(Map::of);
  }

  private static Map<Tags, Number> rows(Object... tagsAndValues) {
    Map<Tags, Number> rows = new LinkedHashMap<>();
    for (int i = 0; i < tagsAndValues.length; i += 2) {
      rows.put((Tags) tagsAndValues[i], (Number) tagsAndValues[i + 1]);
    }
    return rows;
  }

  @Test
  void multiGaugePublishesOneSeriesPerRowAndDropsVanishedOnesAndAddsNewOnes() {
    AtomicReference<Map<Tags, Number>> data =
        new AtomicReference<>(
            rows(
                Tags.of("permission", "read", "origin", "share"), 3,
                Tags.of("permission", "read", "origin", "invite"), 1));
    engine.multiGauge(NAME).tagKeys("permission", "origin").rows(data::get);
    engine.start();
    assertNull(registry.find(NAME).gauge());

    executor.runNext();
    assertEquals(
        3.0, registry.get(NAME).tag("permission", "read").tag("origin", "share").gauge().value());
    assertEquals(1.0, registry.get(NAME).tag("origin", "invite").gauge().value());

    data.set(
        rows(
            Tags.of("permission", "read", "origin", "share"), 4,
            Tags.of("permission", "write", "origin", "share"), 7));
    executor.runNext();

    assertEquals(
        4.0, registry.get(NAME).tag("permission", "read").tag("origin", "share").gauge().value());
    assertEquals(7.0, registry.get(NAME).tag("permission", "write").gauge().value());
    assertNull(registry.find(NAME).tag("origin", "invite").gauge());
  }

  @Test
  void multiGaugeKeepsTheSameMeterForARowThatSurvives() {
    AtomicReference<Map<Tags, Number>> data =
        new AtomicReference<>(rows(Tags.of("kind", "a"), 1, Tags.of("kind", "b"), 2));
    engine.multiGauge(NAME).tagKeys("kind").rows(data::get);
    engine.start();
    executor.runNext();
    Gauge before = registry.get(NAME).tag("kind", "a").gauge();

    data.set(rows(Tags.of("kind", "a"), 5, Tags.of("kind", "c"), 9));
    executor.runNext();
    data.set(rows(Tags.of("kind", "a"), 6, Tags.of("kind", "c"), 9));
    executor.runNext();

    assertSame(before, registry.get(NAME).tag("kind", "a").gauge());
    assertEquals(6.0, before.value());
  }

  @Test
  void multiGaugeRowsWithWrongKeysOrBlankValuesFailTheRefreshAndKeepTheLastRows() {
    AtomicReference<Map<Tags, Number>> data =
        new AtomicReference<>(rows(Tags.of("state", "active", "protected", "true"), 2));
    engine.multiGauge(NAME).tagKeys("state", "protected").rows(data::get);
    engine.start();
    executor.runNext();

    for (Map<Tags, Number> bad :
        List.of(
            rows(Tags.of("state", "active"), 5),
            rows(Tags.of("state", "active", "protected", "true", "extra", "x"), 5),
            rows(Tags.of("state", "active", "other", "true"), 5),
            rows(Tags.of("state", "active", "protected", " "), 5),
            rows(Tags.of("state", "active", "protected", "true"), Double.NaN),
            rows(Tags.empty(), 5))) {
      data.set(bad);
      engine.refreshAll();
    }
    data.set(null);
    engine.refreshAll();

    assertEquals(
        2.0, registry.get(NAME).tag("state", "active").tag("protected", "true").gauge().value());
    assertEquals(7.0, errors());
  }

  @Test
  void descriptionAndBaseUnitAreCarriedByEveryGauge() {
    engine.gauge(NAME).description("Stored bytes").baseUnit("bytes").value(() -> 1);
    engine
        .multiGauge(NAME + ".m")
        .description("Nodes by kind")
        .baseUnit("nodes")
        .tagKeys("kind")
        .rows(() -> Map.of(Tags.of("kind", "a"), 1));
    engine.start();
    executor.runNext();

    assertEquals("Stored bytes", valueGauge().getId().getDescription());
    assertEquals("bytes", valueGauge().getId().getBaseUnit());
    Gauge row = registry.get(NAME + ".m").gauge();
    assertEquals("Nodes by kind", row.getId().getDescription());
    assertEquals("nodes", row.getId().getBaseUnit());
  }

  @Test
  void anErrorThrownByASupplierDoesNotStopTheEngineNorTheHealthyGauges() {
    AtomicInteger healthy = new AtomicInteger();
    engine.gauge(NAME).value(healthy::incrementAndGet);
    engine
        .gauge(NAME + ".b")
        .value(
            () -> {
              throw new NoClassDefFoundError("com/example/Missing");
            });
    engine.start();

    for (int i = 0; i < 5; i++) {
      executor.runNext();
      assertEquals(1, executor.pending());
      now.set(now.get().plus(REFRESH));
    }

    assertEquals(5, healthy.get());
    assertEquals(5.0, valueGauge().value());
    assertEquals(
        5.0,
        registry
            .get(UsageGaugeRefresher.REFRESH_ERRORS)
            .tag(UsageGaugeRefresher.METRIC_TAG, NAME + ".b")
            .functionCounter()
            .count());
  }

  @Test
  void aVirtualMachineErrorDoesNotStopTheLaterGaugesAndIsCountedAndRescheduled() {
    AtomicInteger healthy = new AtomicInteger();
    engine
        .gauge(NAME + ".a")
        .value(
            () -> {
              throw new OutOfMemoryError("heap");
            });
    engine.gauge(NAME).value(healthy::incrementAndGet);
    engine.start();

    executor.runNext();

    assertEquals(1, healthy.get());
    assertEquals(1, executor.pending());
    assertEquals(
        1.0,
        registry
            .get(UsageGaugeRefresher.REFRESH_ERRORS)
            .tag(UsageGaugeRefresher.METRIC_TAG, NAME + ".a")
            .functionCounter()
            .count());
  }

  @Test
  void aStackOverflowBeforeAHealthyGaugeNeverStopsItOnTheRealExecutor() throws Exception {
    assertFailingGaugeDoesNotStopTheNext(new StackOverflowError());
  }

  @Test
  void aNoClassDefFoundErrorBeforeAHealthyGaugeNeverStopsItOnTheRealExecutor() throws Exception {
    assertFailingGaugeDoesNotStopTheNext(new NoClassDefFoundError("com/example/Missing"));
  }

  private void assertFailingGaugeDoesNotStopTheNext(Error failure) throws Exception {
    MeterRegistry real = new SimpleMeterRegistry();
    CountDownLatch threeRuns = new CountDownLatch(3);
    UsageGaugeRefresher engineUnderTest = newReal(real, Duration.ofSeconds(1));
    engineUnderTest
        .gauge(NAME + ".a")
        .value(
            () -> {
              throw failure;
            });
    engineUnderTest
        .gauge(NAME)
        .value(
            () -> {
              threeRuns.countDown();
              return 1;
            });
    engineUnderTest.start();
    try {
      assertTrue(threeRuns.await(30, TimeUnit.SECONDS), "healthy gauge stopped refreshing");
    } finally {
      engineUnderTest.stop();
    }

    assertTrue(
        real.get(UsageGaugeRefresher.REFRESH_ERRORS)
                .tag(UsageGaugeRefresher.METRIC_TAG, NAME + ".a")
                .functionCounter()
                .count()
            >= 3.0);
    assertEquals(1.0, real.get(NAME).gauge().value());
  }

  @Test
  void idleStopOnTheRealExecutorReturnsPromptly() throws Exception {
    CountDownLatch firstRun = new CountDownLatch(1);
    UsageGaugeRefresher real = newReal(new SimpleMeterRegistry(), Duration.ofMinutes(15));
    real.gauge(NAME)
        .value(
            () -> {
              firstRun.countDown();
              return 1;
            });
    real.start();
    assertTrue(firstRun.await(5, TimeUnit.SECONDS));
    Thread.sleep(200);

    long start = System.nanoTime();
    real.stop();
    long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

    assertTrue(millis < 1_000, "idle stop took " + millis + " ms");
  }

  @Test
  void stopWaitsForARunningRefreshThenReturns() throws Exception {
    CountDownLatch running = new CountDownLatch(1);
    AtomicInteger finished = new AtomicInteger();
    UsageGaugeRefresher real = newReal(new SimpleMeterRegistry(), Duration.ofSeconds(1));
    real.gauge(NAME)
        .value(
            () -> {
              running.countDown();
              try {
                Thread.sleep(300);
              } catch (InterruptedException e) {
                throw new IllegalStateException(e);
              }
              return finished.incrementAndGet();
            });
    real.start();
    assertTrue(running.await(5, TimeUnit.SECONDS));

    real.stop();

    assertEquals(1, finished.get());
  }
}
