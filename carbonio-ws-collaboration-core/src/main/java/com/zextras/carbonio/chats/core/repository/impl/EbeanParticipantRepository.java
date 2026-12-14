// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.repository.impl;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.data.entity.ParticipantId;
import com.zextras.carbonio.chats.core.data.model.StaleParticipant;
import com.zextras.carbonio.chats.core.repository.ParticipantRepository;
import io.ebean.Database;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

@Singleton
public class EbeanParticipantRepository implements ParticipantRepository {

  private final Database db;

  @Inject
  public EbeanParticipantRepository(Database db) {
    this.db = db;
  }

  @Override
  public Optional<Participant> getById(String meetingId, String userId) {
    return Optional.ofNullable(db.find(Participant.class, ParticipantId.create(meetingId, userId)));
  }

  @Override
  public Optional<Participant> getByUserId(String userId) {
    return db.find(Participant.class).where().eq("id.userId", userId).findOneOrEmpty();
  }

  @Override
  public Optional<Participant> getByQueueId(String queueId) {
    return db.find(Participant.class).where().eq("queue_id", queueId).findOneOrEmpty();
  }

  @Override
  public List<Participant> getByMeetingId(String meetingId) {
    return db.find(Participant.class).where().eq("id.meetingId", meetingId).findList();
  }

  @Override
  public Participant insert(Participant participant) {
    db.insert(participant);
    return participant;
  }

  @Override
  public Participant update(Participant participant) {
    db.update(participant);
    return participant;
  }

  @Override
  public boolean remove(Participant participant) {
    return db.delete(participant);
  }

  @Override
  public boolean removeUnlessJoinedAfter(String meetingId, String userId, OffsetDateTime since) {
    return db.find(Participant.class)
            .where()
            .eq("id.meetingId", meetingId)
            .eq("id.userId", userId)
            .le("updatedAt", since)
            .delete()
        > 0;
  }

  @Override
  public void clear(String meetingId) {
    db.find(Participant.class).where().eq("id.meetingId", meetingId).delete();
  }

  @Override
  public List<StaleParticipant> claimStaleParticipants(Duration staleParticipantAge) {
    return db.sqlQuery(
            "UPDATE CHATS.PARTICIPANT SET UPDATED_AT = now()"
                + " WHERE UPDATED_AT < now() - :seconds * interval '1 second'"
                + " RETURNING MEETING_ID, USER_ID, QUEUE_ID")
        .setParameter("seconds", staleParticipantAge.toSeconds())
        .mapTo(
            (row, rowNumber) ->
                new StaleParticipant(row.getString(1), row.getString(2), row.getString(3)))
        .findList();
  }
}
