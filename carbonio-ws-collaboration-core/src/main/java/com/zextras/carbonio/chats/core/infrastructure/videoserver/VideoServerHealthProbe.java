// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Singleton
public class VideoServerHealthProbe {

  public static final Duration INTERVAL = Duration.ofSeconds(5);

  private final VideoServerService videoServerService;
  private final ScheduledExecutorService scheduler;

  @Inject
  public VideoServerHealthProbe(VideoServerService videoServerService) {
    this(
        videoServerService,
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("Video server health probe").daemon().factory()));
  }

  VideoServerHealthProbe(
      VideoServerService videoServerService, ScheduledExecutorService scheduler) {
    this.videoServerService = videoServerService;
    this.scheduler = scheduler;
  }

  public void start() {
    scheduler.scheduleWithFixedDelay(this::probe, 0, INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
    ChatsLogger.info("Video server health probe scheduled every " + INTERVAL.toSeconds() + "s");
  }

  void probe() {
    try {
      videoServerService.probe();
    } catch (Exception e) {
      ChatsLogger.warn("Video server health probe failed", e);
    }
  }
}
