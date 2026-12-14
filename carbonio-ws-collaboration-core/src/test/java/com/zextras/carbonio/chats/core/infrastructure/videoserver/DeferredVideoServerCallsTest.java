// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.exception.VideoServerUnreachableException;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

@UnitTest
class DeferredVideoServerCallsTest {

  private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
  private final DeferredVideoServerCalls deferredCalls =
      new DeferredVideoServerCalls(scheduler, DeferredVideoServerCalls.GRACE);
  private final Logger logger = (Logger) LoggerFactory.getLogger(ChatsLogger.class);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @BeforeEach
  void captureLogs() {
    logs.start();
    logger.addAppender(logs);
  }

  @AfterEach
  void releaseLogs() {
    logger.detachAppender(logs);
  }

  private ILoggingEvent onlyLog() {
    List<ILoggingEvent> events = logs.list;
    assertEquals(1, events.size());
    return events.getFirst();
  }

  private static DeferredVideoServerCalls withAnHourOfGrace() {
    return new DeferredVideoServerCalls(
        DeferredVideoServerCalls.newScheduler(), Duration.ofHours(1));
  }

  private static Duration since(long started) {
    return Duration.ofNanos(System.nanoTime() - started);
  }

  @Test
  void grace_isLongEnoughForTheClientToLeaveFirst_andShortEnoughToEnforce() {
    assertEquals(Duration.ofMillis(1500), DeferredVideoServerCalls.GRACE);
  }

  @Test
  void schedule_runsTheCallOnceAfterTheGrace_notBefore() {
    AtomicInteger calls = new AtomicInteger();

    deferredCalls.schedule("Test call", calls::incrementAndGet);

    ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
    verify(scheduler).schedule(task.capture(), eq(1500L), eq(TimeUnit.MILLISECONDS));
    assertEquals(0, calls.get());
    task.getValue().run();
    assertEquals(1, calls.get());
  }

  @Test
  void scheduling_neverRunsTheCallInTheCallerThread() {
    deferredCalls.schedule(
        "Test call",
        () -> {
          throw new IllegalStateException("must not run now");
        });

    verify(scheduler, never()).execute(any());
    verify(scheduler).schedule(any(Runnable.class), anyLong(), any());
  }

  @Test
  void successfulCall_logsNothing() {
    deferredCalls.run("Test call", () -> {});

    assertTrue(logs.list.isEmpty());
  }

  @Test
  void unreachableVideoServer_isLogged_notThrown() {
    assertDoesNotThrow(
        () ->
            deferredCalls.run(
                "Test call",
                () -> {
                  throw new VideoServerUnreachableException("Videoserver not reachable at /x");
                }));

    ILoggingEvent log = onlyLog();
    assertEquals(Level.WARN, log.getLevel());
    assertEquals(
        "Test call not done, the videoserver is unreachable: Videoserver not reachable at /x",
        log.getFormattedMessage());
  }

  @Test
  void rejectedCall_isLoggedAtWarnWithItsCode_notThrown() {
    assertDoesNotThrow(
        () ->
            deferredCalls.run(
                "Test call",
                () -> {
                  throw new VideoServerException(
                      "Videoserver DeleteRoom failed with status 500 (internal): boom");
                }));

    ILoggingEvent log = onlyLog();
    assertEquals(Level.WARN, log.getLevel());
    assertEquals(
        "Test call failed: Videoserver DeleteRoom failed with status 500 (internal): boom",
        log.getFormattedMessage());
  }

  @Test
  void unexpectedFailure_isLoggedAsAnError_notThrown() {
    assertDoesNotThrow(
        () ->
            deferredCalls.run(
                "Test call",
                () -> {
                  throw new IllegalStateException("database down");
                }));

    ILoggingEvent log = onlyLog();
    assertEquals(Level.ERROR, log.getLevel());
    assertEquals("Test call failed", log.getFormattedMessage());
  }

  @Test
  void flush_runsTheWaitingCallsAtOnce_withoutWaitingForTheirGrace() {
    DeferredVideoServerCalls calls = withAnHourOfGrace();
    AtomicInteger runs = new AtomicInteger();
    calls.schedule("Test call", runs::incrementAndGet);
    calls.schedule("Test call", runs::incrementAndGet);

    long started = System.nanoTime();
    calls.flush(Duration.ofSeconds(5));

    assertEquals(2, runs.get());
    assertTrue(since(started).compareTo(Duration.ofSeconds(1)) < 0);
  }

  @Test
  void flush_neverRunsACallTwice() {
    AtomicInteger first = new AtomicInteger();
    AtomicInteger second = new AtomicInteger();
    deferredCalls.schedule("First call", first::incrementAndGet);
    deferredCalls.schedule("Second call", second::incrementAndGet);
    ArgumentCaptor<Runnable> tasks = ArgumentCaptor.forClass(Runnable.class);
    verify(scheduler, times(2))
        .schedule(tasks.capture(), eq(1500L), eq(TimeUnit.MILLISECONDS));
    tasks.getAllValues().getFirst().run();

    deferredCalls.flush(Duration.ofSeconds(1));
    tasks.getAllValues().getLast().run();

    assertEquals(1, first.get());
    assertEquals(1, second.get());
  }

  @Test
  void flush_givesUpAfterItsBudget_andSaysHowManyCallsAreLeft() {
    DeferredVideoServerCalls calls = withAnHourOfGrace();
    CountDownLatch release = new CountDownLatch(1);
    calls.schedule(
        "Stuck call",
        () -> {
          try {
            release.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });

    long started = System.nanoTime();
    calls.flush(Duration.ofMillis(200));
    Duration took = since(started);
    release.countDown();

    assertTrue(took.compareTo(Duration.ofSeconds(2)) < 0);
    ILoggingEvent last = logs.list.getLast();
    assertEquals(Level.WARN, last.getLevel());
    assertEquals(
        "1 deferred videoserver calls not done before shutting down",
        last.getFormattedMessage());
  }

  @Test
  void afterFlush_aCallRunsAtOnceInTheCallerThread() {
    DeferredVideoServerCalls calls = withAnHourOfGrace();
    calls.flush(Duration.ofSeconds(1));
    AtomicReference<Thread> ranIn = new AtomicReference<>();

    calls.schedule("Late call", () -> ranIn.set(Thread.currentThread()));

    assertSame(Thread.currentThread(), ranIn.get());
  }
}
