// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.messaging;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.async.model.MessageReceived;
import com.zextras.carbonio.async.model.WsEvent;
import com.zextras.carbonio.chats.core.infrastructure.event.EventDispatcher;
import com.zextras.carbonio.chats.core.repository.SubscriptionRepository;
import com.zextras.carbonio.chats.model.TimelineMessageDto;
import jakarta.annotation.Nullable;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.function.Function;

@Singleton
public class MessageReceivedBroadcaster {

  private final SubscriptionRepository subscriptionRepository;
  private final EventDispatcher eventDispatcher;

  @Inject
  public MessageReceivedBroadcaster(
      SubscriptionRepository subscriptionRepository, EventDispatcher eventDispatcher) {
    this.subscriptionRepository = subscriptionRepository;
    this.eventDispatcher = eventDispatcher;
  }

  /**
   * Broadcasts a MessageReceived event to the room members. The quoted original is sent to every
   * member, also to those whose cleared history is after it.
   */
  public void broadcast(String roomId, TimelineMessageDto message, @Nullable String tempId) {
    broadcastMessageEvent(
        roomId, message, visible -> MessageReceived.create().message(visible).tempId(tempId));
  }

  /**
   * Broadcasts to every room member an event built around the given message. A reply whose quoted
   * original could not be resolved is sent without {@code replyToId}.
   */
  public void broadcastMessageEvent(
      String roomId, TimelineMessageDto message, Function<TimelineMessageDto, WsEvent> event) {
    List<String> memberIds = subscriptionRepository.getUserIdsByRoomId(roomId);
    TimelineMessageDto replied = message.getRepliedMessage();
    boolean quoteResolved = replied != null && replied.getCreatedAt() != null;
    eventDispatcher.sendWsEvent(
        memberIds,
        event.apply(
            message.getReplyToId() == null || quoteResolved ? message : withoutQuote(message)));
  }

  private static TimelineMessageDto withoutQuote(TimelineMessageDto message) {
    return TimelineMessageDto.create()
        .id(message.getId())
        .roomId(message.getRoomId())
        .senderId(message.getSenderId())
        .text(message.getText())
        .createdAt(message.getCreatedAt())
        .editedInfo(message.getEditedInfo())
        .deletedInfo(message.getDeletedInfo())
        .forwardedInfo(message.getForwardedInfo())
        .attachment(message.getAttachment())
        .reactions(message.getReactions());
  }

  /** Sends an event only to the members who can see an item created at that time. */
  public void broadcastToMembersWhoCanAccess(
      String roomId, OffsetDateTime itemCreatedAt, WsEvent event) {
    List<String> allowed = subscriptionRepository.getUserIdsWhoCanAccess(roomId, itemCreatedAt);
    if (!allowed.isEmpty()) {
      eventDispatcher.sendWsEvent(allowed, event);
    }
  }
}
