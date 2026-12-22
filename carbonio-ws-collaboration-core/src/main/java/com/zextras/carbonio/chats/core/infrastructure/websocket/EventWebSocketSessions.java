// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.websocket;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import jakarta.websocket.Session;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Singleton
public class EventWebSocketSessions {

  public static final String USER_ID_PROPERTY = EventWebSocketSessions.class.getName() + ".userId";

  private static final String DEFAULT_VERSION = "1.6.0";

  record SessionInfo(String userId, WeakReference<Session> sessionRef) {}

  private final ConcurrentHashMap<String, SessionInfo> sessionInfoMap = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, Set<String>> sessionIdsByUser = new ConcurrentHashMap<>();
  private final SessionPingManager pingManager;

  @Inject
  public EventWebSocketSessions(SessionPingManager pingManager) {
    this.pingManager = pingManager;
  }

  public static String userIdOf(Session session) {
    return session.getUserProperties().get(USER_ID_PROPERTY) instanceof String userId
        ? userId
        : null;
  }

  public static String versionOf(Session session) {
    String subprotocol = session.getNegotiatedSubprotocol();
    return subprotocol != null && !subprotocol.isBlank() ? subprotocol : DEFAULT_VERSION;
  }

  public void add(Session session) {
    String userId = userIdOf(session);
    sessionInfoMap.put(session.getId(), new SessionInfo(userId, new WeakReference<>(session)));
    if (userId != null)
      sessionIdsByUser.compute(
          userId,
          (key, ids) -> {
            Set<String> result = ids != null ? ids : ConcurrentHashMap.newKeySet();
            result.add(session.getId());
            return result;
          });
    pingManager.start(session);
  }

  public boolean remove(String sessionId) {
    pingManager.stop(sessionId);
    SessionInfo info = sessionInfoMap.remove(sessionId);
    if (info == null) return false;
    if (info.userId() != null)
      sessionIdsByUser.computeIfPresent(
          info.userId(),
          (key, ids) -> {
            ids.remove(sessionId);
            return ids.isEmpty() ? null : ids;
          });
    return true;
  }

  public List<Session> sessionsOf(String userId) {
    Set<String> ids = sessionIdsByUser.get(userId);
    if (ids == null) return List.of();
    return ids.stream().map(this::get).flatMap(Optional::stream).toList();
  }

  public Optional<Session> get(String sessionId) {
    SessionInfo info = sessionInfoMap.get(sessionId);
    if (info == null) return Optional.empty();
    return Optional.ofNullable(info.sessionRef().get()).filter(Session::isOpen);
  }

  public void broadcast(String message) {
    sessionInfoMap.forEach(
        (id, info) -> {
          Session s = info.sessionRef().get();
          if (s == null) {
            remove(id);
          } else if (s.isOpen()) {
            try {
              s.getAsyncRemote().sendText(message);
            } catch (Exception e) {
              ChatsLogger.warn(
                  String.format("Error sending event to user/queue '%s/%s'", info.userId(), id), e);
            }
          }
        });
  }

  public int sessionCount() {
    return sessionInfoMap.size();
  }

  public int connectedUserCount() {
    return sessionIdsByUser.size();
  }

  public boolean isOpen(String sessionId) {
    SessionInfo info = sessionInfoMap.get(sessionId);
    return info != null && isOpen(info);
  }

  public Map<String, String> openSessionUserIds() {
    Map<String, String> open = new HashMap<>();
    sessionInfoMap.forEach(
        (id, info) -> {
          if (isOpen(info)) {
            open.put(id, info.userId());
          }
        });
    return open;
  }

  private static boolean isOpen(SessionInfo info) {
    Session s = info.sessionRef().get();
    return s != null && s.isOpen();
  }
}
