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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Singleton
public class DeferredVideoServerCalls {

  public static final Duration GRACE = Duration.ofMillis(1500);

  private static final int THREADS = 4;

  private final ScheduledExecutorService scheduler;
  private final Duration grace;

  @Inject
  public DeferredVideoServerCalls() {
    this(
        Executors.newScheduledThreadPool(
            THREADS,
            Thread.ofPlatform().name("Video server deferred call ", 1).daemon().factory()),
        GRACE);
  }

  protected DeferredVideoServerCalls(ScheduledExecutorService scheduler, Duration grace) {
    this.scheduler = scheduler;
    this.grace = grace;
  }

  public void schedule(String action, Runnable call) {
    scheduler.schedule(() -> run(action, call), grace.toMillis(), TimeUnit.MILLISECONDS);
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
}
