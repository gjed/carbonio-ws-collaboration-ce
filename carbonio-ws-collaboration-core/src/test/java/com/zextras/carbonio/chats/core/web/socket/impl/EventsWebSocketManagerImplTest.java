// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.web.socket.impl;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerMonitor;
import com.zextras.carbonio.chats.core.web.socket.EventWebSocketSessions;
import com.zextras.carbonio.chats.core.web.socket.versioning.WebsocketVersionMigrator;
import jakarta.servlet.http.HttpSession;
import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.Session;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

@UnitTest
class EventsWebSocketManagerImplTest {

  private EventsWebSocketManagerImpl manager;
  private Session session;
  private ObjectMapper objectMapper;
  private EventWebSocketSessions sessions;
  private VideoServerMonitor videoServerMonitor;
  private RemoteEndpoint.Async remote;
  private UUID sessionId;

  private static final UUID SENDER_USER_ID =
      UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
  private static final UUID MEETING_ID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
  private static final UUID OTHER_USER_ID = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

  @BeforeEach
  void setUp() {
    objectMapper = new ObjectMapper();
    WebsocketVersionMigrator migrator = mock(WebsocketVersionMigrator.class);
    sessions = mock(EventWebSocketSessions.class);
    videoServerMonitor = mock(VideoServerMonitor.class);

    manager =
        new EventsWebSocketManagerImpl(objectMapper, migrator, sessions, videoServerMonitor);

    session = mock(Session.class);
    HttpSession httpSession = mock(HttpSession.class);
    Map<String, Object> userProps = new HashMap<>();
    userProps.put(HttpSession.class.getName(), httpSession);
    when(session.getUserProperties()).thenReturn(userProps);
    when(httpSession.getAttribute("userId")).thenReturn(SENDER_USER_ID.toString());
    when(session.isOpen()).thenReturn(true);
    sessionId = UUID.randomUUID();
    when(session.getId()).thenReturn(sessionId.toString());
    remote = mock(RemoteEndpoint.Async.class);
    when(session.getAsyncRemote()).thenReturn(remote);
    when(session.getNegotiatedSubprotocol()).thenReturn("");
  }

  @Test
  void onOpen_registersTheSessionBeforeAnnouncingIt() throws Exception {
    manager.onOpen(session);

    InOrder order = inOrder(sessions, remote);
    order.verify(sessions).add(session);
    order.verify(remote).sendObject(any());
  }

  @Test
  void onOpen_afterAnnouncingTheSession_tellsItIfMeetingMediaIsUnavailable() throws Exception {
    manager.onOpen(session);

    InOrder order = inOrder(remote, videoServerMonitor);
    order.verify(remote).sendObject(any());
    order.verify(videoServerMonitor).notifyIfUnavailable(session);
  }

  @Test
  void onClose_unregistersTheSession() {
    when(sessions.remove(sessionId.toString())).thenReturn(true);

    manager.onClose(session);

    verify(sessions).remove(sessionId.toString());
  }

  @Test
  void keepMySeatMessageFromAnOlderClient_isIgnored() throws Exception {
    String json =
        objectMapper
            .createObjectNode()
            .put("type", "IceRestart")
            .put("meetingId", MEETING_ID.toString())
            .toString();

    manager.onMessage(session, json);

    verify(remote, never()).sendObject(any());
    verify(session, never()).close();
  }

  @Test
  void uplinkStatusUpdateFromAnOlderClient_isIgnored() throws Exception {
    String json =
        objectMapper
            .createObjectNode()
            .put("type", "UplinkStatusUpdate")
            .put("meetingId", MEETING_ID.toString())
            .put("changedAt", 1700000000003L)
            .put("networkScore", 7)
            .toString();

    manager.onMessage(session, json);

    verify(remote, never()).sendObject(any());
    verify(session, never()).close();
  }
}
