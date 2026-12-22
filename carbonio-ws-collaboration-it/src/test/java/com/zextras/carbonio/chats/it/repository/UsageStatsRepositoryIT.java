// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.carbonio.chats.core.data.type.FileMetadataType;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.repository.UsageStatsRepository;
import com.zextras.carbonio.chats.it.annotations.ApiIntegrationTest;
import com.zextras.carbonio.chats.it.utils.IntegrationTestUtils;
import com.zextras.carbonio.chats.it.utils.MeetingTestUtils;
import com.zextras.carbonio.chats.model.RoomTypeDto;
import io.ebean.Database;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@ApiIntegrationTest
class UsageStatsRepositoryIT {

  private final UsageStatsRepository usageStatsRepository;
  private final IntegrationTestUtils integrationTestUtils;
  private final MeetingTestUtils meetingTestUtils;
  private final Database database;

  public UsageStatsRepositoryIT(
      UsageStatsRepository usageStatsRepository,
      IntegrationTestUtils integrationTestUtils,
      MeetingTestUtils meetingTestUtils,
      Database database) {
    this.usageStatsRepository = usageStatsRepository;
    this.integrationTestUtils = integrationTestUtils;
    this.meetingTestUtils = meetingTestUtils;
    this.database = database;
  }

  private final UUID user1 = UUID.randomUUID();
  private final UUID user2 = UUID.randomUUID();
  private final UUID user3 = UUID.randomUUID();
  private final UUID guest = UUID.randomUUID();
  private final UUID groupRoom = UUID.randomUUID();
  private final UUID otherGroupRoom = UUID.randomUUID();
  private final UUID oneToOneRoom = UUID.randomUUID();
  private final UUID temporaryRoom = UUID.randomUUID();

  private void update(String sql, String id) {
    database.sqlUpdate(sql).setParameter("id", id).execute();
  }

  private String message(UUID sender, String sql) {
    String id = UUID.randomUUID().toString();
    integrationTestUtils.generateAndSaveMessage(id, groupRoom, sender, "text");
    if (sql != null) {
      update(sql, id);
    }
    return id;
  }

  private void seed() {
    integrationTestUtils.generateAndSaveRoom(
        groupRoom, RoomTypeDto.GROUP, "group", List.of(user1, user2, user3));
    integrationTestUtils.generateAndSaveRoom(
        otherGroupRoom, RoomTypeDto.GROUP, "other", List.of(user1, guest));
    integrationTestUtils.generateAndSaveRoom(
        oneToOneRoom, RoomTypeDto.ONE_TO_ONE, null, List.of(user1, user2));
    integrationTestUtils.generateAndSaveRoom(
        temporaryRoom, RoomTypeDto.TEMPORARY, "temporary", List.of(user1));
    database
        .sqlUpdate("UPDATE chats.subscription SET external = true WHERE user_id = :id")
        .setParameter("id", guest.toString())
        .execute();

    String firstText = message(user1, null);
    String attachmentId = UUID.randomUUID().toString();
    integrationTestUtils.generateAndSaveFileMetadata(
        UUID.fromString(attachmentId),
        "a.txt",
        "text/plain",
        FileMetadataType.ATTACHMENT,
        100L,
        user1,
        groupRoom);
    integrationTestUtils.generateAndSaveFileMetadata(
        UUID.randomUUID(),
        "b.txt",
        "text/plain",
        FileMetadataType.ATTACHMENT,
        250L,
        user1,
        groupRoom);
    integrationTestUtils.generateAndSaveFileMetadata(
        UUID.randomUUID(),
        "picture.png",
        "image/png",
        FileMetadataType.ROOM_AVATAR,
        999L,
        user1,
        groupRoom);

    database
        .sqlUpdate("UPDATE chats.message SET reply_to_id = :reply WHERE id = :id")
        .setParameter("reply", firstText)
        .setParameter("id", message(user2, null))
        .execute();
    database
        .sqlUpdate("UPDATE chats.message SET attachment_id = :attachment WHERE id = :id")
        .setParameter("attachment", attachmentId)
        .setParameter("id", message(user1, null))
        .execute();
    message(user2, "UPDATE chats.message SET forwarded = true WHERE id = :id");
    message(user1, "UPDATE chats.message SET deleted = true WHERE id = :id");
    message(user2, "UPDATE chats.message SET deleted = true, forwarded = true WHERE id = :id");
    integrationTestUtils.setMessageTime(message(user3, null), OffsetDateTime.now().minusDays(40));
    integrationTestUtils.setMessageTime(message(guest, null), OffsetDateTime.now().minusDays(29));

    meetingTestUtils.generateAndSaveMeeting(groupRoom, MeetingType.PERMANENT, List.of(), false);
    meetingTestUtils.generateAndSaveMeeting(
        otherGroupRoom, MeetingType.SCHEDULED, List.of(), false);
  }

  @Test
  @DisplayName("Every aggregate reads the seeded database")
  void aggregatesReadTheDatabase() {
    seed();

    assertEquals(
        Map.of("GROUP", 2L, "ONE_TO_ONE", 1L, "TEMPORARY", 1L),
        usageStatsRepository.countRoomsByType());
    assertEquals(
        Map.of("GROUP", 5L, "ONE_TO_ONE", 2L, "TEMPORARY", 1L),
        usageStatsRepository.countMembershipsByRoomType());
    assertEquals(3L, usageStatsRepository.countMemberUsers());
    assertEquals(
        Map.of("text", 3L, "reply", 1L, "attachment", 1L, "forwarded", 1L, "deleted", 2L),
        usageStatsRepository.countMessagesByKind());
    assertEquals(2L, usageStatsRepository.countAttachments());
    assertEquals(350L, usageStatsRepository.sumAttachmentBytes());
    assertEquals(
        Map.of("PERMANENT", 1L, "SCHEDULED", 1L), usageStatsRepository.countMeetingsByType());
  }

  @Test
  @DisplayName("The distinct senders window keeps messages inside it and drops older ones")
  void distinctSendersWithinTheWindow() {
    seed();

    assertEquals(3L, usageStatsRepository.countDistinctSendersWithin(Duration.ofDays(30)));
    assertEquals(4L, usageStatsRepository.countDistinctSendersWithin(Duration.ofDays(60)));
    assertEquals(2L, usageStatsRepository.countDistinctSendersWithin(Duration.ofDays(7)));
  }

  @Test
  @DisplayName("An empty database yields zeros and empty groups")
  void emptyDatabase() {
    assertEquals(Map.of(), usageStatsRepository.countRoomsByType());
    assertEquals(Map.of(), usageStatsRepository.countMembershipsByRoomType());
    assertEquals(Map.of(), usageStatsRepository.countMessagesByKind());
    assertEquals(Map.of(), usageStatsRepository.countMeetingsByType());
    assertEquals(0L, usageStatsRepository.countMemberUsers());
    assertEquals(0L, usageStatsRepository.countDistinctSendersWithin(Duration.ofDays(30)));
    assertEquals(0L, usageStatsRepository.countAttachments());
    assertEquals(0L, usageStatsRepository.sumAttachmentBytes());
  }

  @Test
  @DisplayName("The migration creates the index that serves the distinct senders window")
  void senderWindowIndexExists() {
    String definition =
        database
            .sqlQuery(
                "SELECT indexdef FROM pg_indexes WHERE schemaname = 'chats'"
                    + " AND indexname = 'message_created_at_sender_idx'")
            .findOne()
            .getString("indexdef");

    assertEquals(
        "CREATE INDEX message_created_at_sender_idx ON chats.message USING btree (created_at)"
            + " INCLUDE (sender_id)",
        definition);
  }
}
