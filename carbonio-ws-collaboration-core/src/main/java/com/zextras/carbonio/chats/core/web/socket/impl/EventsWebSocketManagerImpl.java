// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.web.socket.impl;

import static com.zextras.carbonio.chats.core.web.socket.EventWebSocketSessions.userIdOf;
import static com.zextras.carbonio.chats.core.web.socket.EventWebSocketSessions.versionOf;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.async.model.DomainEvent;
import com.zextras.carbonio.async.model.EventType;
import com.zextras.carbonio.async.model.WebsocketConnected;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerMonitor;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.web.socket.EventWebSocketSessions;
import com.zextras.carbonio.chats.core.web.socket.EventsWebSocketManager;
import com.zextras.carbonio.chats.core.web.socket.versioning.WebsocketVersionMigrator;
import jakarta.websocket.OnClose;
import jakarta.websocket.OnError;
import jakarta.websocket.OnMessage;
import jakarta.websocket.OnOpen;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpoint;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

@Singleton
@ServerEndpoint(value = "/events")
public class EventsWebSocketManagerImpl implements EventsWebSocketManager {

  private final EventWebSocketSessions sessions;
  private final ObjectMapper objectMapper;
  private final WebsocketVersionMigrator migrator;
  private final VideoServerMonitor videoServerMonitor;

  @Inject
  public EventsWebSocketManagerImpl(
      ObjectMapper objectMapper,
      WebsocketVersionMigrator migrator,
      EventWebSocketSessions sessions,
      VideoServerMonitor videoServerMonitor) {
    this.objectMapper = objectMapper;
    this.migrator = migrator;
    this.sessions = sessions;
    this.videoServerMonitor = videoServerMonitor;
  }

  @Override
  @OnOpen
  public void onOpen(Session session) throws IOException {
    sessions.add(session);
    DomainEvent wsConnected =
        WebsocketConnected.create()
            .queueId(UUID.fromString(session.getId()))
            .type(EventType.WEBSOCKET_CONNECTED)
            .sentDate(OffsetDateTime.now());
    session
        .getAsyncRemote()
        .sendObject(migrator.downgradeIfNeeded(wsConnected, versionOf(session)));
    videoServerMonitor.notifyIfUnavailable(session);
  }

  @Override
  @OnMessage
  public void onMessage(Session session, String message) {
    if (message == null || message.isBlank()) return;

    try {
      ObjectNode node = objectMapper.readValue(message, ObjectNode.class);
      Optional<JsonNode> optTypeKey = getKey(node, "type");
      if (optTypeKey.isEmpty() || !session.isOpen()) return;
      String type = optTypeKey.get().asText();
      switch (type) {
        case "ping", "PING", "Ping" -> sendPong(session);
        default ->
            ChatsLogger.info(
                String.format("Unknown event type '%s' when parsing websocket message", type));
      }
    } catch (Exception e) {
      UUID userId = UUID.fromString(userIdOf(session));
      UUID queueId = UUID.fromString(session.getId());
      String userQueue = userId + "/" + queueId;
      ChatsLogger.warn(String.format("Error sending pong to user/queue '%s'", userQueue));
      try {
        session.close();
      } catch (Exception closeException) {
        ChatsLogger.warn(
            String.format(
                "Error closing websocket session after a message failure for user/queue '%s'",
                userQueue));
      }
    }
  }

  private void sendPong(Session session) throws JsonProcessingException {
    var pong = DomainEvent.create().type(EventType.PONG).sentDate(OffsetDateTime.now());
    session.getAsyncRemote().sendObject(migrator.downgradeIfNeeded(pong, versionOf(session)));
  }

  @Override
  @OnClose
  public void onClose(Session session) {
    handleSessionClose(session);
  }

  @Override
  @OnError
  public void onError(Session session, Throwable throwable) {
    handleSessionClose(session);
    try {
      session.close();
    } catch (Exception e) {
      ChatsLogger.warn(
          String.format(
              "Error closing websocket session for user/queue '%s/%s'",
              userIdOf(session), session.getId()));
    }
  }

  private void handleSessionClose(Session session) {
    if (!sessions.remove(session.getId())) return;
    onSessionDisconnected(UUID.fromString(session.getId()));
  }

  private Optional<JsonNode> getKey(ObjectNode node, String key) {
    try {
      return Optional.of(node.get(key));
    } catch (NullPointerException e) {
      return Optional.empty();
    }
  }

  protected void onSessionDisconnected(UUID queueId) {}
}
