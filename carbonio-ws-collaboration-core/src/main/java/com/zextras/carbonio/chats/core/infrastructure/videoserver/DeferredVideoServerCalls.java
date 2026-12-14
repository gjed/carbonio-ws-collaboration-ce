// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.exception.VideoServerUnreachableException;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Singleton
public class DeferredVideoServerCalls {

  public static final Duration GRACE = Duration.ofMillis(1500);
  public static final Duration SHUTDOWN_BUDGET = Duration.ofSeconds(5);

  private static final int THREADS = 4;

  private final ScheduledExecutorService scheduler;
  private final Duration grace;
  private final Set<DeferredCall> pending = ConcurrentHashMap.newKeySet();

  @Inject
  public DeferredVideoServerCalls() {
    this(newScheduler(), GRACE);
  }

  protected DeferredVideoServerCalls(ScheduledExecutorService scheduler, Duration grace) {
    this.scheduler = scheduler;
    this.grace = grace;
  }

  static ScheduledThreadPoolExecutor newScheduler() {
    ScheduledThreadPoolExecutor scheduler =
        new ScheduledThreadPoolExecutor(
            THREADS, Thread.ofPlatform().name("Video server deferred call ", 1).daemon().factory());
    scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    return scheduler;
  }

  public void schedule(String action, Runnable call) {
    DeferredCall deferredCall = new DeferredCall(action, call);
    pending.add(deferredCall);
    try {
      scheduler.schedule(deferredCall::runOnce, grace.toMillis(), TimeUnit.MILLISECONDS);
    } catch (RejectedExecutionException e) {
      deferredCall.runOnce();
    }
  }

  /** Runs the waiting calls now, and later calls in the caller's thread, within the budget. */
  public void flush(Duration budget) {
    long deadline = System.nanoTime() + budget.toNanos();
    scheduler.shutdown();
    List<DeferredCall> waiting = List.copyOf(pending);
    if (waiting.isEmpty()) {
      return;
    }
    ChatsLogger.info(
        String.format(
            "Running %d deferred videoserver calls before shutting down", waiting.size()));
    ExecutorService now =
        Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("Video server deferred call at shutdown ", 1).factory());
    waiting.forEach(deferredCall -> now.execute(deferredCall::runOnce));
    now.shutdown();
    try {
      now.awaitTermination(remaining(deadline), TimeUnit.NANOSECONDS);
      scheduler.awaitTermination(remaining(deadline), TimeUnit.NANOSECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    if (!pending.isEmpty()) {
      ChatsLogger.warn(
          String.format(
              "%d deferred videoserver calls not done before shutting down", pending.size()));
    }
  }

  private static long remaining(long deadline) {
    return Math.max(0, deadline - System.nanoTime());
  }

  void run(String action, Runnable call) {
    try {
      call.run();
    } catch (VideoServerUnreachableException e) {
      ChatsLogger.warn(action + " not done, the videoserver is unreachable: " + e.getDebugInfo());
    } catch (VideoServerException e) {
      ChatsLogger.warn(action + " failed: " + e.getDebugInfo());
    } catch (RuntimeException e) {
      ChatsLogger.error(action + " failed", e);
    }
  }

  private final class DeferredCall {

    private final String action;
    private final Runnable call;
    private final AtomicBoolean started = new AtomicBoolean();

    private DeferredCall(String action, Runnable call) {
      this.action = action;
      this.call = call;
    }

    private void runOnce() {
      if (!started.compareAndSet(false, true)) {
        return;
      }
      try {
        run(action, call);
      } finally {
        pending.remove(this);
      }
    }
  }
}
