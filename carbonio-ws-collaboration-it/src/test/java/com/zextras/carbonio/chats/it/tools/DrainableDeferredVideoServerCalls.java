// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.tools;

import static org.awaitility.Awaitility.await;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.DeferredVideoServerCalls;
import java.time.Duration;
import java.util.concurrent.ScheduledThreadPoolExecutor;

@Singleton
public class DrainableDeferredVideoServerCalls extends DeferredVideoServerCalls {

  private static final Duration IDLE_TIMEOUT = Duration.ofSeconds(30);

  private final ScheduledThreadPoolExecutor executor;

  @Inject
  public DrainableDeferredVideoServerCalls() {
    this(
        new ScheduledThreadPoolExecutor(
            1, Thread.ofPlatform().name("IT video server deferred call").daemon().factory()));
  }

  private DrainableDeferredVideoServerCalls(ScheduledThreadPoolExecutor executor) {
    super(executor, GRACE);
    this.executor = executor;
  }

  public void awaitIdle() {
    await()
        .atMost(IDLE_TIMEOUT)
        .pollInterval(Duration.ofMillis(50))
        .until(() -> executor.getCompletedTaskCount() == executor.getTaskCount());
  }
}
