// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.event.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.google.inject.name.Named;
import com.rabbitmq.client.AMQP.BasicProperties;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.Recoverable;
import com.rabbitmq.client.RecoveryListener;
import com.zextras.carbonio.async.model.DomainEvent;
import com.zextras.carbonio.async.model.WsEvent;
import com.zextras.carbonio.chats.core.exception.EventDispatcherException;
import com.zextras.carbonio.chats.core.infrastructure.event.EventDispatcher;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

@Singleton
public class EventDispatcherRabbitMq implements EventDispatcher {

  private static final String EXCHANGE = "wsc.events";
  private static final String USERS_HEADER = "users";
  private static final String QUEUE_ID_HEADER = "queueId";
  private static final String VIDEO_SERVER_HEADER = "videoserver";
  private static final String VIDEO_SERVER_STARTED_HEADER = "videoserver-started";
  private static final String VIDEO_SERVER_SHUTDOWN_HEADER = "videoserver-shutdown";
  private static final String RESYNC_HEADER = "resync";
  private static final BasicProperties RESYNC =
      new BasicProperties.Builder().headers(Map.of(RESYNC_HEADER, true)).build();
  private static final int MAX_PENDING_EVENTS = 10_000;
  private static final int MAX_USERS_PER_MESSAGE = 1_000;

  private final ObjectMapper objectMapper;
  private final Connection connection;
  private final AtomicReference<Channel> channel = new AtomicReference<>();
  private final AtomicLong dropped = new AtomicLong();
  private final AtomicBoolean eventsLost = new AtomicBoolean();
  private final ThreadPoolExecutor publisher =
      new ThreadPoolExecutor(
          1,
          1,
          0L,
          TimeUnit.MILLISECONDS,
          new ArrayBlockingQueue<>(MAX_PENDING_EVENTS),
          Thread.ofPlatform().name("wsc-event-publisher").daemon().factory(),
          (event, executor) -> drop("too many events waiting for the broker"));

  @Inject
  public EventDispatcherRabbitMq(
      @Named("publisher") Connection connection, ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
    this.connection = connection;
    try {
      channel.set(openChannel());
    } catch (IOException e) {
      throw new EventDispatcherException("Could not connect the event dispatcher to the broker", e);
    }
    watchConnection();
    Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "Event dispatcher shutdown"));
  }

  private void watchConnection() {
    connection.addShutdownListener(
        cause -> {
          if (!cause.isInitiatedByApplication())
            ChatsLogger.warn(
                "Event dispatcher lost the message broker connection, dropping events until it is"
                    + " back");
        });
    if (!(connection instanceof Recoverable recoverable)) return;
    recoverable.addRecoveryListener(
        new RecoveryListener() {
          @Override
          public void handleRecovery(Recoverable recoverable) {
            ChatsLogger.info("Event dispatcher recovered the message broker connection");
            publisher.execute(EventDispatcherRabbitMq.this::resyncIfEventsLost);
          }

          @Override
          public void handleRecoveryStarted(Recoverable recoverable) {
            ChatsLogger.info("Event dispatcher is recovering the message broker connection");
          }
        });
  }

  private Channel openChannel() throws IOException {
    return connection.createChannel();
  }

  private Channel channel() throws IOException {
    Channel current = channel.get();
    if (current.isOpen()) return current;
    Channel opened = openChannel();
    channel.set(opened);
    return opened;
  }

  @Override
  public boolean isAlive() {
    return channel.get().isOpen();
  }

  @Override
  public void sendToUserExchange(String userId, DomainEvent event) {
    sendToUserExchange(List.of(userId), event);
  }

  @Override
  public void sendToUserExchange(List<String> usersIds, DomainEvent event) {
    if (usersIds.isEmpty()) return;
    serialize(event, event.getType()).ifPresent(body -> publishToUsers(usersIds, body));
  }

  @Override
  public void sendToUserQueue(String userId, String queueId, DomainEvent event) {
    serialize(event, event.getType())
        .ifPresent(body -> publish(Map.of(QUEUE_ID_HEADER, queueId), body));
  }

  @Override
  public void sendWsEvent(String userId, WsEvent event) {
    sendWsEvent(List.of(userId), event);
  }

  @Override
  public void sendWsEvent(List<String> usersIds, WsEvent event) {
    if (usersIds.isEmpty()) return;
    serialize(event, event.getType()).ifPresent(body -> publishToUsers(usersIds, body));
  }

  @Override
  public void sendVideoServerHeartbeat(String emitter) {
    publish(Map.of(VIDEO_SERVER_HEADER, emitter), new byte[0]);
  }

  @Override
  public void sendVideoServerStarted(String emitter) {
    publish(Map.of(VIDEO_SERVER_HEADER, emitter, VIDEO_SERVER_STARTED_HEADER, true), new byte[0]);
  }

  @Override
  public void sendVideoServerShutdown(String emitter) {
    publish(Map.of(VIDEO_SERVER_HEADER, emitter, VIDEO_SERVER_SHUTDOWN_HEADER, true), new byte[0]);
  }

  private Optional<byte[]> serialize(Object event, Object type) {
    try {
      return Optional.of(objectMapper.writeValueAsBytes(event));
    } catch (JsonProcessingException e) {
      ChatsLogger.warn(String.format("Unable to serialize event '%s'", type), e);
      return Optional.empty();
    }
  }

  private void publishToUsers(List<String> usersIds, byte[] body) {
    for (int from = 0; from < usersIds.size(); from += MAX_USERS_PER_MESSAGE) {
      int to = Math.min(usersIds.size(), from + MAX_USERS_PER_MESSAGE);
      publish(Map.of(USERS_HEADER, List.copyOf(usersIds.subList(from, to))), body);
    }
  }

  private void publish(Map<String, Object> headers, byte[] body) {
    BasicProperties properties = new BasicProperties.Builder().headers(headers).build();
    publisher.execute(
        () -> {
          try {
            channel().basicPublish(EXCHANGE, "", properties, body);
          } catch (Exception e) {
            drop("the broker refused it: " + e.getMessage());
            return;
          }
          resyncIfEventsLost();
        });
  }

  // users on every instance may have missed a dropped event: their clients reload on resync
  private void resyncIfEventsLost() {
    if (!eventsLost.getAndSet(false)) return;
    try {
      channel().basicPublish(EXCHANGE, "", RESYNC, new byte[0]);
      ChatsLogger.info("Events were dropped, asking every instance to resync its clients");
    } catch (Exception e) {
      eventsLost.set(true);
    }
  }

  private void drop(String reason) {
    eventsLost.set(true);
    long count = dropped.incrementAndGet();
    if (count % 1_000 == 1)
      ChatsLogger.warn(String.format("Event dropped, %s (%d dropped so far)", reason, count));
  }

  @Override
  public void stop() {
    publisher.shutdown();
    try {
      publisher.awaitTermination(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    try {
      if (connection.isOpen()) connection.close();
    } catch (Exception e) {
      ChatsLogger.error("Error closing the event dispatcher connection", e);
    }
  }
}
