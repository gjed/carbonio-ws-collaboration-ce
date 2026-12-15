// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.async.model.EventType;
import com.zextras.carbonio.async.model.MeetingParticipantClashed;
import com.zextras.carbonio.async.model.MeetingParticipantJoined;
import com.zextras.carbonio.async.model.MeetingParticipantLeft;
import com.zextras.carbonio.async.model.MeetingParticipantLeftReason;
import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.data.entity.Room;
import com.zextras.carbonio.chats.core.data.entity.Subscription;
import com.zextras.carbonio.chats.core.data.model.StaleParticipant;
import com.zextras.carbonio.chats.core.data.type.JoinStatus;
import com.zextras.carbonio.chats.core.exception.BadRequestException;
import com.zextras.carbonio.chats.core.exception.ConflictException;
import com.zextras.carbonio.chats.core.exception.ForbiddenException;
import com.zextras.carbonio.chats.core.exception.NotFoundException;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.infrastructure.event.EventDispatcher;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConnection;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerService;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.repository.ParticipantRepository;
import com.zextras.carbonio.chats.core.service.*;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.AudioStreamSettingsDto;
import com.zextras.carbonio.chats.model.HandStatusDto;
import com.zextras.carbonio.chats.model.RoomTypeDto;
import jakarta.validation.constraints.NotNull;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Singleton
public class ParticipantServiceImpl implements ParticipantService {

  public static final Duration RECENT_PARTICIPANT_TIME = Duration.ofMinutes(10);
  private static final long RECENTLY_REMOVED_LIMIT = 100_000;

  private final MeetingService meetingService;
  private final RoomService roomService;
  private final MembersService membersService;
  private final ParticipantRepository participantRepository;
  private final VideoServerService videoServerService;
  protected final EventDispatcher eventDispatcher;
  private final Clock clock;
  private final Cache<RemovedParticipant, Boolean> recentlyRemoved;

  @Inject
  public ParticipantServiceImpl(
      MeetingService meetingService,
      RoomService roomService,
      MembersService membersService,
      ParticipantRepository participantRepository,
      VideoServerService videoServerService,
      EventDispatcher eventDispatcher,
      Clock clock) {
    this.meetingService = meetingService;
    this.roomService = roomService;
    this.membersService = membersService;
    this.participantRepository = participantRepository;
    this.videoServerService = videoServerService;
    this.eventDispatcher = eventDispatcher;
    this.clock = clock;
    this.recentlyRemoved =
        Caffeine.newBuilder()
            .expireAfterWrite(RECENT_PARTICIPANT_TIME)
            .maximumSize(RECENTLY_REMOVED_LIMIT)
            .ticker(() -> TimeUnit.MILLISECONDS.toNanos(clock.millis()))
            .executor(Runnable::run)
            .build();
  }

  @Override
  public JoinStatus insertMeetingParticipant(UUID meetingId, UserPrincipal currentUser) {

    Meeting meeting = validateMeeting(meetingId);
    Room room = validateMeetingRoom(meeting);

    return meeting.getParticipants().stream()
        .filter(participant -> participant.getUserId().equals(currentUser.getId()))
        .findFirst()
        .map(participant -> handleExistingParticipant(meeting, currentUser, room, participant))
        .orElseGet(() -> handleNewParticipant(meeting, currentUser, room));
  }

  // Validates and retrieves the meeting
  protected Meeting validateMeeting(UUID meetingId) {
    return meetingService
        .getMeetingEntity(meetingId)
        .orElseThrow(
            () -> new NotFoundException(String.format("Meeting '%s' not found", meetingId)));
  }

  // Validates and retrieves the associated room
  protected Room validateMeetingRoom(Meeting meeting) {
    return roomService
        .getRoom(UUID.fromString(meeting.getRoomId()))
        .orElseThrow(
            () -> new NotFoundException(String.format("Room '%s' not found", meeting.getRoomId())));
  }

  // Handles logic when the user is already a participant
  protected JoinStatus handleExistingParticipant(
      Meeting meeting, UserPrincipal currentUser, Room room, Participant participant) {
    if (participant.getQueueId().equals(currentUser.getQueueId().toString())) {
      throw new ConflictException("User is already inserted into the meeting");
    } else {
      destroyMeetingParticipantClashed(meeting, participant, currentUser, room);
      addMeetingParticipant(meeting, currentUser, room);
      participantRepository.update(participant.queueId(currentUser.getQueueId().toString()));
    }
    return JoinStatus.ACCEPTED;
  }

  // Handles logic for new participants based on meeting type
  private JoinStatus handleNewParticipant(Meeting meeting, UserPrincipal currentUser, Room room) {

    return switch (meeting.getMeetingType()) {
      case SCHEDULED -> handleScheduledMeetingParticipant(meeting, currentUser, room);
      case PERMANENT -> handlePermanentMeetingParticipant(meeting, currentUser, room);
    };
  }

  // Handles joining for a scheduled meeting
  private JoinStatus handleScheduledMeetingParticipant(
      Meeting meeting, UserPrincipal currentUser, Room room) {

    boolean isRoomOwner =
        room.getSubscriptions().stream()
            .anyMatch(s -> s.getUserId().equals(currentUser.getId()) && s.isOwner());
    if (!isRoomOwner) {
      throw new ForbiddenException("User cannot join the meeting");
    }

    return joinMeetingParticipant(meeting, currentUser, room);
  }

  @NotNull
  protected JoinStatus joinMeetingParticipant(
      Meeting meeting, UserPrincipal currentUser, Room room) {
    if (participantRepository.getById(meeting.getId(), currentUser.getId()).isEmpty()) {
      addMeetingParticipant(meeting, currentUser, room);
      Participant participant =
          Participant.create(meeting, currentUser.getId())
              .queueId(currentUser.getQueueId().toString())
              .createdAt(OffsetDateTime.now(clock));
      participantRepository.insert(participant);
    }
    return JoinStatus.ACCEPTED;
  }

  // Handles joining for a permanent meeting
  protected JoinStatus handlePermanentMeetingParticipant(
      Meeting meeting, UserPrincipal currentUser, Room room) {

    boolean isRoomMember =
        room.getSubscriptions().stream().anyMatch(s -> s.getUserId().equals(currentUser.getId()));
    if (!isRoomMember) {
      throw new ForbiddenException("User cannot join the meeting");
    }

    return joinMeetingParticipant(meeting, currentUser, room);
  }

  private void addMeetingParticipant(Meeting meeting, UserPrincipal currentUser, Room room) {
    if (!Boolean.TRUE.equals(meeting.getActive())) {
      throw new VideoServerException(
          "No videoserver meeting found for the meeting " + meeting.getId());
    }
    eventDispatcher.sendToUserExchange(
        room.getSubscriptions().stream().map(Subscription::getUserId).toList(),
        MeetingParticipantJoined.create()
            .meetingId(UUID.fromString(meeting.getId()))
            .userId(currentUser.getUUID())
            .type(EventType.MEETING_PARTICIPANT_JOINED)
            .sentDate(OffsetDateTime.now()));
  }

  private void destroyMeetingParticipantClashed(
      Meeting meeting, Participant participant, UserPrincipal currentUser, Room room) {
    eventDispatcher.sendToUserExchange(
        room.getSubscriptions().stream().map(Subscription::getUserId).toList(),
        MeetingParticipantLeft.create()
            .meetingId(UUID.fromString(meeting.getId()))
            .userId(currentUser.getUUID())
            .reason(MeetingParticipantLeftReason.LEFT)
            .type(EventType.MEETING_PARTICIPANT_LEFT)
            .sentDate(OffsetDateTime.now()));
    eventDispatcher.sendToUserQueue(
        currentUser.getId(),
        participant.getQueueId(),
        MeetingParticipantClashed.create()
            .meetingId(UUID.fromString(meeting.getId()))
            .type(EventType.MEETING_PARTICIPANT_CLASHED)
            .sentDate(OffsetDateTime.now()));
  }

  /**
   * Removes a participant from the meeting when called by API
   *
   * @param meetingId the meeting ID
   * @param currentUser the current user
   */
  @Override
  public void removeMeetingParticipant(UUID meetingId, UserPrincipal currentUser) {
    Meeting meeting = validateMeeting(meetingId);
    Room room =
        roomService.getRoomAndValidateUser(
            UUID.fromString(meeting.getRoomId()), currentUser, false);
    removeMeetingParticipant(meeting, room, currentUser.getUUID());
  }

  /**
   * Removes a participant from the meeting when member is removed from the room
   *
   * @param meeting the meeting
   * @param room the room
   * @param userId the user ID
   */
  @Override
  public void removeMeetingParticipant(Meeting meeting, Room room, UUID userId) {
    meeting.getParticipants().stream()
        .filter(p -> userId.toString().equals(p.getUserId()))
        .toList()
        .forEach(
            participant ->
                removeMeetingParticipant(
                    participant, meeting, room, MeetingParticipantLeftReason.LEFT));
  }

  @Override
  public void removeMeetingParticipant(UUID queueId) {
    participantRepository
        .getByQueueId(queueId.toString())
        .ifPresent(
            participant ->
                roomService
                    .getRoom(UUID.fromString(participant.getMeeting().getRoomId()))
                    .ifPresent(
                        room ->
                            removeMeetingParticipant(
                                participant.getMeeting(),
                                room,
                                UUID.fromString(participant.getUserId()))));
  }

  @Override
  public void removeStaleParticipants(Duration staleParticipantAge) {
    participantRepository
        .claimStaleParticipants(staleParticipantAge)
        .forEach(this::removeStaleParticipant);
  }

  private void removeStaleParticipant(StaleParticipant participant) {
    try {
      removeMeetingParticipant(UUID.fromString(participant.queueId()));
      ChatsLogger.info(
          String.format(
              "Removed stale participant '%s' from meeting '%s'",
              participant.userId(), participant.meetingId()));
    } catch (Exception e) {
      ChatsLogger.warn(
          String.format(
              "Unable to remove inactive participant '%s' from meeting '%s': %s",
              participant.userId(), participant.meetingId(), e.getMessage()));
    }
  }

  /**
   * Kicks a participant out of the meeting. Only a moderator (room owner) who is in the meeting can
   * kick: every room member receives {@link MeetingParticipantLeft} with reason {@link
   * MeetingParticipantLeftReason#KICKED}.
   *
   * @param meetingId the meeting ID
   * @param userId the ID of the user to kick
   * @param currentUser the moderator performing the kick
   */
  @Override
  public void kickMeetingParticipant(UUID meetingId, UUID userId, UserPrincipal currentUser) {
    Meeting meeting = validateMeeting(meetingId);
    Room room =
        roomService.getRoomAndValidateUser(UUID.fromString(meeting.getRoomId()), currentUser, true);
    if (RoomTypeDto.ONE_TO_ONE.equals(room.getType())) {
      throw new BadRequestException("Cannot kick a participant from a one-to-one meeting");
    }
    if (userId.equals(currentUser.getUUID())) {
      throw new BadRequestException("User cannot kick itself from the meeting");
    }
    validateMeetingParticipant(currentUser.getId(), meeting);
    Participant participant =
        meeting.getParticipants().stream()
            .filter(p -> userId.toString().equals(p.getUserId()))
            .findFirst()
            .orElseThrow(
                () ->
                    new NotFoundException(
                        String.format(
                            "User '%s' is not a participant of meeting '%s'", userId, meetingId)));
    removeMeetingParticipant(participant, meeting, room, MeetingParticipantLeftReason.KICKED);
  }

  private void removeMeetingParticipant(
      Participant participant, Meeting meeting, Room room, MeetingParticipantLeftReason reason) {
    boolean kicked = MeetingParticipantLeftReason.KICKED.equals(reason);
    if (!kicked) {
      videoServerService.destroyMeetingParticipant(participant.getUserId(), meeting.getId());
    }
    participantRepository.remove(participant);
    rememberRemoved(meeting.getId(), participant.getUserId());
    notifyParticipantLeft(participant.getUserId(), meeting, room, reason);
    if (kicked) {
      try {
        videoServerService.kickMeetingParticipant(participant.getUserId(), meeting.getId());
      } catch (RuntimeException e) {
        ChatsLogger.warn(
            String.format(
                "Removal of kicked participant %s from the videoserver room of meeting %s failed",
                participant.getUserId(), meeting.getId()),
            e);
      }
    }
    afterParticipantLeft(participant.getUserId(), meeting, room);
  }

  @Override
  public boolean removeDisconnectedParticipant(
      Meeting meeting, String userId, OffsetDateTime notJoinedAfter) {
    Optional<Room> room = roomService.getRoom(UUID.fromString(meeting.getRoomId()));
    if (room.isEmpty()
        || !participantRepository.removeUnlessJoinedAfter(
            meeting.getId(), userId, notJoinedAfter)) {
      return false;
    }
    rememberRemoved(meeting.getId(), userId);
    videoServerService.destroyMeetingParticipant(userId, meeting.getId());
    notifyParticipantLeft(userId, meeting, room.get(), MeetingParticipantLeftReason.LEFT);
    afterParticipantLeft(userId, meeting, room.get());
    return true;
  }

  private void notifyParticipantLeft(
      String userId, Meeting meeting, Room room, MeetingParticipantLeftReason reason) {
    eventDispatcher.sendToUserExchange(
        room.getSubscriptions().stream().map(Subscription::getUserId).toList(),
        MeetingParticipantLeft.create()
            .meetingId(UUID.fromString(meeting.getId()))
            .userId(UUID.fromString(userId))
            .reason(reason)
            .type(EventType.MEETING_PARTICIPANT_LEFT)
            .sentDate(OffsetDateTime.now()));
  }

  private void afterParticipantLeft(String userId, Meeting meeting, Room room) {
    if (participantRepository.getByMeetingId(meeting.getId()).isEmpty()) {
      meetingService.stopMeeting(
          UserPrincipal.create(UUID.fromString(userId)), UUID.fromString(meeting.getId()));
    }
    cleanupTemporaryMember(userId, room);
  }

  private void cleanupTemporaryMember(String userId, Room room) {
    room.getSubscriptions().stream()
        .filter(s -> s.getUserId().equals(userId))
        .findFirst()
        .ifPresent(
            s -> {
              if (s.isTemporary()) {
                membersService.deleteRoomMember(s.getUserId(), room);
              }
            });
  }

  @Override
  public void updateAudioStream(
      UUID meetingId, AudioStreamSettingsDto audioStreamSettingsDto, UserPrincipal currentUser) {
    String userToModerate = audioStreamSettingsDto.getUserToModerate();
    if (!Boolean.FALSE.equals(audioStreamSettingsDto.isEnabled())
        || userToModerate == null
        || userToModerate.equals(currentUser.getId())) {
      throw new BadRequestException(
          "Only a moderator muting another participant can change the audio of a meeting");
    }
    Meeting meeting = validateMeeting(meetingId);
    Participant participant = validateMeetingParticipant(userToModerate, meeting);
    validateModeratorAction(participant.getUserId(), meeting, currentUser, false);
    videoServerService.muteAudioStream(
        participant.getUserId(), meetingId.toString(), currentUser.getId());
  }

  private Participant validateAndGetParticipant(
      Meeting meeting, String userToModerate, UserPrincipal currentUser) {

    String userId = userToModerate != null ? userToModerate : currentUser.getId();

    return validateMeetingParticipant(userId, meeting);
  }

  private void validateModeratorAction(
      String userId, Meeting meeting, UserPrincipal currentUser, boolean shouldBeEnabled) {
    if (!userId.equals(currentUser.getId())) {
      if (shouldBeEnabled) {
        throw new BadRequestException(
            String.format(
                "User '%s' cannot perform this action for user '%s'", currentUser.getId(), userId));
      }
      roomService.getRoomAndValidateUser(UUID.fromString(meeting.getRoomId()), currentUser, true);
      validateMeetingParticipant(currentUser.getId(), meeting);
    }
  }

  @Override
  public VideoServerConnection getMediaConnection(UUID meetingId, UserPrincipal currentUser) {
    Meeting meeting = validateMeeting(meetingId);
    validateMeetingParticipant(currentUser.getId(), meeting);
    if (!Boolean.TRUE.equals(meeting.getActive())) {
      throw new BadRequestException(String.format("Meeting '%s' is not active", meetingId));
    }
    return videoServerService.getConnection(currentUser.getId(), meeting.getId());
  }

  private Participant validateMeetingParticipant(String userId, Meeting meeting) {
    return meeting.getParticipants().stream()
        .filter(p -> userId.equals(p.getUserId()))
        .findAny()
        .orElseThrow(
            () -> {
              return new NotFoundException(
                  String.format("User '%s' not found into meeting '%s'", userId, meeting.getId()));
            });
  }

  @Override
  public void updateHandStatus(
      UUID meetingId, HandStatusDto handStatusDto, UserPrincipal currentUser) {
    Meeting meeting = validateMeeting(meetingId);
    Participant participant =
        validateAndGetParticipant(meeting, handStatusDto.getUserToModerate(), currentUser);
    validateModeratorAction(
        participant.getUserId(), meeting, currentUser, handStatusDto.isRaised());

    boolean byModerator = !participant.getUserId().equals(currentUser.getId());
    videoServerService.setHandRaised(
        participant.getUserId(),
        meetingId.toString(),
        Boolean.TRUE.equals(handStatusDto.isRaised()),
        byModerator ? currentUser.getId() : null);
  }

  @Override
  public void clear(UUID meetingId) {
    participantRepository
        .getByMeetingId(meetingId.toString())
        .forEach(participant -> rememberRemoved(meetingId.toString(), participant.getUserId()));
    participantRepository.clear(meetingId.toString());
  }

  @Override
  public void validateCurrentOrRecentParticipant(UUID meetingId, UserPrincipal currentUser) {
    if (recentlyRemoved.getIfPresent(
            new RemovedParticipant(meetingId.toString(), currentUser.getId()))
        == null) {
      validateMeetingParticipant(currentUser.getId(), validateMeeting(meetingId));
    }
  }

  private void rememberRemoved(String meetingId, String userId) {
    recentlyRemoved.put(new RemovedParticipant(meetingId, userId), Boolean.TRUE);
  }

  private record RemovedParticipant(String meetingId, String userId) {}

  @Override
  public Optional<Participant> getByQueueId(UUID queueId) {
    return participantRepository.getByQueueId(queueId.toString());
  }
}
