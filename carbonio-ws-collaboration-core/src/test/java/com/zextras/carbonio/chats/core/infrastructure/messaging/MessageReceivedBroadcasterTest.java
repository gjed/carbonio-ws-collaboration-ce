// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.messaging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zextras.carbonio.async.model.MessagePinned;
import com.zextras.carbonio.async.model.Typing;
import com.zextras.carbonio.async.model.WsEvent;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.config.JacksonConfig;
import com.zextras.carbonio.chats.core.infrastructure.event.EventDispatcher;
import com.zextras.carbonio.chats.core.repository.SubscriptionRepository;
import com.zextras.carbonio.chats.model.TimelineMessageDto;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@UnitTest
class MessageReceivedBroadcasterTest {

  private static final String ROOM = "room";
  private static final OffsetDateTime T = OffsetDateTime.parse("2026-01-01T10:00:00Z");

  private final SubscriptionRepository subscriptionRepository = mock(SubscriptionRepository.class);
  private final EventDispatcher eventDispatcher = mock(EventDispatcher.class);
  private final MessageReceivedBroadcaster broadcaster =
      new MessageReceivedBroadcaster(subscriptionRepository, eventDispatcher);
  private final ObjectMapper objectMapper = new JacksonConfig().get();

  private TimelineMessageDto messageReplyingTo(OffsetDateTime originalAt) {
    return TimelineMessageDto.create()
        .id("m")
        .roomId(ROOM)
        .senderId("a")
        .text("t")
        .createdAt(T.plusDays(1))
        .replyToId("orig")
        .repliedMessage(
            TimelineMessageDto.create()
                .id("orig")
                .roomId(ROOM)
                .senderId("a")
                .text("secret")
                .createdAt(originalAt));
  }

  @Test
  void theQuoteFreeCopyKnowsEveryMessageProperty() {
    assertEquals(
        Set.of(
            "id",
            "roomId",
            "senderId",
            "text",
            "createdAt",
            "replyToId",
            "editedInfo",
            "deletedInfo",
            "forwardedInfo",
            "attachment",
            "reactions",
            "repliedMessage"),
        Arrays.stream(TimelineMessageDto.class.getDeclaredFields())
            .filter(field -> !java.lang.reflect.Modifier.isStatic(field.getModifiers()))
            .map(java.lang.reflect.Field::getName)
            .collect(Collectors.toSet()));
  }

  @Test
  void sendsTheQuoteToEveryMemberInOnePayloadWithoutMutatingTheMessage() throws Exception {
    when(subscriptionRepository.getUserIdsByRoomId(ROOM)).thenReturn(List.of("early", "cleared"));
    TimelineMessageDto message = messageReplyingTo(T);

    broadcaster.broadcast(ROOM, message, "tmp");

    ArgumentCaptor<WsEvent> payload = ArgumentCaptor.forClass(WsEvent.class);
    verify(eventDispatcher, times(1))
        .sendWsEvent(eq(List.of("early", "cleared")), payload.capture());
    String json = json(payload.getValue());
    assertTrue(json.contains("secret"));
    assertTrue(json.contains("\"replyToId\":\"orig\""));
    assertTrue(json.contains("\"tempId\":\"tmp\""));
    assertNotNull(message.getRepliedMessage());
  }

  @Test
  void genericEventKeepsTheTypeAndTheQuote() throws Exception {
    when(subscriptionRepository.getUserIdsByRoomId(ROOM)).thenReturn(List.of("early", "cleared"));
    TimelineMessageDto message = messageReplyingTo(T);

    broadcaster.broadcastMessageEvent(
        ROOM,
        message,
        visible ->
            MessagePinned.create()
                .messageId("m")
                .roomId(ROOM)
                .pinnedBy("a")
                .timestamp(T)
                .message(visible));

    ArgumentCaptor<WsEvent> payload = ArgumentCaptor.forClass(WsEvent.class);
    verify(eventDispatcher, times(1))
        .sendWsEvent(eq(List.of("early", "cleared")), payload.capture());
    String json = json(payload.getValue());
    assertTrue(json.contains("secret"));
    assertTrue(json.contains("\"type\":\"MessagePinned\""));
  }

  @Test
  void messageWithoutReplySendsSinglePayload() throws Exception {
    when(subscriptionRepository.getUserIdsByRoomId(ROOM)).thenReturn(List.of("a", "b"));

    broadcaster.broadcast(
        ROOM,
        TimelineMessageDto.create().id("m").roomId(ROOM).senderId("a").text("t").createdAt(T),
        null);

    verify(eventDispatcher, times(1)).sendWsEvent(eq(List.of("a", "b")), any(WsEvent.class));
  }

  @Test
  void replyWhoseQuoteIsNotResolvedIsSentWithoutReplyToId() throws Exception {
    when(subscriptionRepository.getUserIdsByRoomId(ROOM)).thenReturn(List.of("a", "b"));
    TimelineMessageDto message = messageReplyingTo(T).repliedMessage(null);

    broadcaster.broadcast(ROOM, message, null);

    ArgumentCaptor<WsEvent> payload = ArgumentCaptor.forClass(WsEvent.class);
    verify(eventDispatcher, times(1)).sendWsEvent(eq(List.of("a", "b")), payload.capture());
    assertFalse(json(payload.getValue()).contains("replyToId"));
  }

  private final WsEvent event = Typing.create().roomId(ROOM).userId("a");

  private String json(WsEvent event) throws Exception {
    return objectMapper.writeValueAsString(event);
  }

  @Test
  void accessEventGoesOnlyToMembersWhoCanAccessTheItem() {
    when(subscriptionRepository.getUserIdsWhoCanAccess(ROOM, T))
        .thenReturn(List.of("early", "other"));

    broadcaster.broadcastToMembersWhoCanAccess(ROOM, T, event);

    verify(eventDispatcher, times(1)).sendWsEvent(eq(List.of("early", "other")), eq(event));
    verify(subscriptionRepository, never()).getUserIdsByRoomId(anyString());
  }

  @Test
  void accessEventWithNoAllowedMemberSendsNothing() {
    when(subscriptionRepository.getUserIdsWhoCanAccess(ROOM, T)).thenReturn(List.of());

    broadcaster.broadcastToMembersWhoCanAccess(ROOM, T, event);

    verify(eventDispatcher, never()).sendWsEvent(anyList(), any(WsEvent.class));
  }

  @Test
  void quoteWithoutCreationDateIsStrippedForEveryone() throws Exception {
    when(subscriptionRepository.getUserIdsByRoomId(ROOM)).thenReturn(List.of("a", "b"));
    TimelineMessageDto message = messageReplyingTo(T);
    message.getRepliedMessage().createdAt(null);

    broadcaster.broadcast(ROOM, message, null);

    ArgumentCaptor<WsEvent> payload = ArgumentCaptor.forClass(WsEvent.class);
    verify(eventDispatcher, times(1)).sendWsEvent(eq(List.of("a", "b")), payload.capture());
    assertFalse(json(payload.getValue()).contains("secret"));
  }
}
