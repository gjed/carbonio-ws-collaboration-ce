// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.async.model.DomainEvent;
import com.zextras.carbonio.async.model.EventType;
import com.zextras.carbonio.async.model.MessageBrokerDisconnected;
import com.zextras.carbonio.async.model.MessageBrokerRestored;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.infrastructure.websocket.EventWebSocketSessions;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import jakarta.websocket.Session;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

@Singleton
public class VideoServerMonitor {

  private static final Duration HEARTBEAT_TIMEOUT = Duration.ofSeconds(60);
  private static final Duration CHECK_INTERVAL = Duration.ofSeconds(5);
  // relays can swap events, so a heartbeat sent just before a shutdown may arrive after it
  private static final Duration LATE_HEARTBEAT_WINDOW = Duration.ofSeconds(10);

  private final EventWebSocketSessions sessions;
  private final ObjectMapper objectMapper;
  private final Clock clock;
  private final Map<String, VideoServer> videoServers = new HashMap<>();
  private boolean brokerConnected = true;
  private boolean available;

  private enum State {
    UP,
    SILENT,
    SHUT_DOWN
  }

  private record VideoServer(State state, Instant seenAt) {
    VideoServer silenced() {
      return state == State.UP ? new VideoServer(State.SILENT, seenAt) : this;
    }
  }

  @Inject
  public VideoServerMonitor(
      EventWebSocketSessions sessions, ObjectMapper objectMapper, Clock clock) {
    this(
        sessions,
        objectMapper,
        clock,
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("Video server heartbeat check").daemon().factory()));
  }

  VideoServerMonitor(
      EventWebSocketSessions sessions,
      ObjectMapper objectMapper,
      Clock clock,
      ScheduledExecutorService scheduler) {
    this.sessions = sessions;
    this.objectMapper = objectMapper;
    this.clock = clock;
    scheduler.scheduleWithFixedDelay(
        this::expireStaleHeartbeat,
        CHECK_INTERVAL.toMillis(),
        CHECK_INTERVAL.toMillis(),
        TimeUnit.MILLISECONDS);
  }

  public synchronized void onHeartbeat(String emitter) {
    VideoServer last = videoServers.get(emitter);
    if (last != null && isJustShutDown(last)) return;
    markUp(emitter);
  }

  public synchronized void onStarted(String emitter) {
    markUp(emitter);
  }

  public synchronized void onShutdown(String emitter) {
    track(emitter, State.SHUT_DOWN);
  }

  private void markUp(String emitter) {
    // deliveries still queued when the connection dropped run after onBrokerLost
    if (brokerConnected) track(emitter, State.UP);
  }

  private void track(String emitter, State state) {
    VideoServer last = videoServers.get(emitter);
    if (last == null ? state == State.SHUT_DOWN : last.state() != state) log(emitter, state);
    videoServers.put(emitter, new VideoServer(state, clock.instant()));
    update();
  }

  private boolean isJustShutDown(VideoServer server) {
    return server.state() == State.SHUT_DOWN
        && clock.instant().isBefore(server.seenAt().plus(LATE_HEARTBEAT_WINDOW));
  }

  // heartbeats arrive through the broker, so the first one after it is back marks the server up
  public synchronized void onBrokerLost() {
    brokerConnected = false;
    videoServers.replaceAll((emitter, server) -> server.silenced());
    update();
  }

  public synchronized void onBrokerRecovered() {
    brokerConnected = true;
  }

  // clients reload on Restored; while media is refused here they get it when it comes back
  public synchronized void onEventsLost() {
    if (available) send(availabilityEvent(), sessions::broadcast);
  }

  public synchronized void checkAvailability() {
    if (!available) {
      throw new VideoServerException("Video server events are not reaching this instance");
    }
  }

  // a server that never named itself in a heartbeat is covered by the others
  public synchronized boolean isAvailable(String serverId) {
    VideoServer server = videoServers.get(serverId);
    return available && (server == null || server.state() == State.UP);
  }

  // shut down: Janus reported it, so its rooms and sessions are gone
  public synchronized boolean isShutDown() {
    return !videoServers.isEmpty()
        && videoServers.values().stream().allMatch(server -> server.state() == State.SHUT_DOWN);
  }

  public synchronized boolean isShutDown(String emitter) {
    VideoServer server = videoServers.get(emitter);
    return server != null && server.state() == State.SHUT_DOWN;
  }

  public synchronized void notifyIfUnavailable(Session session) {
    if (!available) send(availabilityEvent(), session.getAsyncRemote()::sendText);
  }

  private synchronized void expireStaleHeartbeat() {
    Instant staleBefore = clock.instant().minus(HEARTBEAT_TIMEOUT);
    videoServers.replaceAll(
        (emitter, server) -> {
          if (server.state() != State.UP || !server.seenAt().isBefore(staleBefore)) return server;
          log(emitter, State.SILENT);
          return server.silenced();
        });
    update();
  }

  private void update() {
    boolean nowAvailable =
        videoServers.values().stream().anyMatch(server -> server.state() == State.UP);
    if (available == nowAvailable) return;
    available = nowAvailable;
    send(availabilityEvent(), sessions::broadcast);
  }

  private static void log(String emitter, State state) {
    String videoServer = "Video server '" + emitter + "' ";
    switch (state) {
      case UP -> ChatsLogger.info(videoServer + "is up");
      case SHUT_DOWN -> ChatsLogger.info(videoServer + "is shut down");
      case SILENT ->
          ChatsLogger.warn(
              videoServer + "sent no heartbeat for " + HEARTBEAT_TIMEOUT.toSeconds() + " seconds");
    }
  }

  private DomainEvent availabilityEvent() {
    return available
        ? MessageBrokerRestored.create().type(EventType.MESSAGE_BROKER_RESTORED)
        : MessageBrokerDisconnected.create().type(EventType.MESSAGE_BROKER_DISCONNECTED);
  }

  private void send(DomainEvent event, Consumer<String> recipients) {
    try {
      recipients.accept(objectMapper.writeValueAsString(event));
    } catch (JsonProcessingException e) {
      ChatsLogger.error("Failed to serialize broker health event", e);
    }
  }
}
