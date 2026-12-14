// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.async.model.DomainEvent;
import com.zextras.carbonio.async.model.EventType;
import com.zextras.carbonio.async.model.MediaType;
import com.zextras.carbonio.async.model.MeetingAudioStreamChanged;
import com.zextras.carbonio.async.model.MeetingMediaStreamChanged;
import com.zextras.carbonio.async.model.MeetingParticipantClashed;
import com.zextras.carbonio.async.model.MeetingParticipantHandRaised;
import com.zextras.carbonio.async.model.MeetingParticipantHandRaisedList;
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
import com.zextras.carbonio.chats.model.JoinSettingsDto;
import com.zextras.carbonio.chats.model.MediaStreamSettingsDto;
import com.zextras.carbonio.chats.model.RoomTypeDto;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Singleton
public class ParticipantServiceImpl implements ParticipantService {

  private final MeetingService meetingService;
  private final RoomService roomService;
  private final MembersService membersService;
  private final ParticipantRepository participantRepository;
  private final VideoServerService videoServerService;
  protected final EventDispatcher eventDispatcher;
  private final Clock clock;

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
  }

  @Override
  public JoinStatus insertMeetingParticipant(
      UUID meetingId, JoinSettingsDto joinSettingsDto, UserPrincipal currentUser) {

    Meeting meeting = validateMeeting(meetingId);
    Room room = validateMeetingRoom(meeting);

    return meeting.getParticipants().stream()
        .filter(participant -> participant.getUserId().equals(currentUser.getId()))
        .findFirst()
        .map(
            participant ->
                handleExistingParticipant(meeting, currentUser, room, participant, joinSettingsDto))
        .orElseGet(() -> handleNewParticipant(meeting, joinSettingsDto, currentUser, room));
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
      Meeting meeting,
      UserPrincipal currentUser,
      Room room,
      Participant participant,
      JoinSettingsDto joinSettingsDto) {
    if (participant.getQueueId().equals(currentUser.getQueueId().toString())) {
      throw new ConflictException("User is already inserted into the meeting");
    } else {
      destroyMeetingParticipantClashed(meeting, participant, currentUser, room);
      addMeetingParticipant(meeting, joinSettingsDto, currentUser, room);
      participantRepository.update(
          participant
              .audioStreamOn(false)
              .videoStreamOn(false)
              .screenStreamOn(false)
              .queueId(currentUser.getQueueId().toString()));
    }
    return JoinStatus.ACCEPTED;
  }

  // Handles logic for new participants based on meeting type
  private JoinStatus handleNewParticipant(
      Meeting meeting, JoinSettingsDto joinSettingsDto, UserPrincipal currentUser, Room room) {

    return switch (meeting.getMeetingType()) {
      case SCHEDULED ->
          handleScheduledMeetingParticipant(meeting, joinSettingsDto, currentUser, room);
      case PERMANENT ->
          handlePermanentMeetingParticipant(meeting, joinSettingsDto, currentUser, room);
    };
  }

  // Handles joining for a scheduled meeting
  private JoinStatus handleScheduledMeetingParticipant(
      Meeting meeting, JoinSettingsDto joinSettingsDto, UserPrincipal currentUser, Room room) {

    boolean isRoomOwner =
        room.getSubscriptions().stream()
            .anyMatch(s -> s.getUserId().equals(currentUser.getId()) && s.isOwner());
    if (!isRoomOwner) {
      throw new ForbiddenException("User cannot join the meeting");
    }

    return joinMeetingParticipant(meeting, currentUser, room, joinSettingsDto);
  }

  @NotNull
  protected JoinStatus joinMeetingParticipant(
      Meeting meeting, UserPrincipal currentUser, Room room, JoinSettingsDto joinSettingsDto) {
    if (participantRepository.getById(meeting.getId(), currentUser.getId()).isEmpty()) {
      addMeetingParticipant(meeting, joinSettingsDto, currentUser, room);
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
      Meeting meeting, JoinSettingsDto joinSettingsDto, UserPrincipal currentUser, Room room) {

    boolean isRoomMember =
        room.getSubscriptions().stream().anyMatch(s -> s.getUserId().equals(currentUser.getId()));
    if (!isRoomMember) {
      throw new ForbiddenException("User cannot join the meeting");
    }

    return joinMeetingParticipant(meeting, currentUser, room, joinSettingsDto);
  }

  private void addMeetingParticipant(
      Meeting meeting, JoinSettingsDto joinSettingsDto, UserPrincipal currentUser, Room room) {
    if (!Boolean.TRUE.equals(meeting.getActive())) {
      throw new VideoServerException("No videoserver meeting found for the meeting " + meeting.getId());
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
    List<Subscription> subscriptions = room.getSubscriptions();
    eventDispatcher.sendToUserExchange(
        subscriptions.stream().map(Subscription::getUserId).toList(),
        MeetingParticipantLeft.create()
            .meetingId(UUID.fromString(meeting.getId()))
            .userId(UUID.fromString(participant.getUserId()))
            .reason(reason)
            .type(EventType.MEETING_PARTICIPANT_LEFT)
            .sentDate(OffsetDateTime.now()));
    if (kicked) {
      try {
        videoServerService.kickMeetingParticipant(participant.getUserId(), meeting.getId());
      } catch (RuntimeException e) {
        ChatsLogger.warn(
            String.format(
                "Removal of kicked participant %s from videoserver room %s not scheduled",
                participant.getUserId(), meeting.getId()),
            e);
      }
    }
    if (participantRepository.getByMeetingId(meeting.getId()).isEmpty()) {
      meetingService.stopMeeting(
          UserPrincipal.create(UUID.fromString(participant.getUserId())),
          UUID.fromString(meeting.getId()));
    }
    cleanupTemporaryMember(participant, room, subscriptions);
  }

  private void cleanupTemporaryMember(
      Participant participant, Room room, List<Subscription> subscriptions) {
    subscriptions.stream()
        .filter(s -> s.getUserId().equals(participant.getUserId()))
        .findFirst()
        .ifPresent(
            s -> {
              if (s.isTemporary()) {
                membersService.deleteRoomMember(s.getUserId(), room);
              }
            });
  }

  @Override
  public void updateMediaStream(
      UUID meetingId, MediaStreamSettingsDto mediaStreamSettingsDto, UserPrincipal currentUser) {
    Meeting meeting = validateMeeting(meetingId);
    Participant participant = validateMeetingParticipant(currentUser.getId(), meeting);

    boolean mediaStreamEnabled = mediaStreamSettingsDto.isEnabled();

    switch (mediaStreamSettingsDto.getType()) {
      case VIDEO:
        if (participant.hasVideoStreamOn() != mediaStreamEnabled) {
          participantRepository.update(participant.videoStreamOn(mediaStreamEnabled));
          sendMediaStreamChanged(meeting, currentUser, MediaType.VIDEO, mediaStreamEnabled);
        }
        break;
      case SCREEN:
        if (participant.hasScreenStreamOn() != mediaStreamEnabled) {
          participantRepository.update(participant.screenStreamOn(mediaStreamEnabled));
          sendMediaStreamChanged(meeting, currentUser, MediaType.SCREEN, mediaStreamEnabled);
        }
        break;
      default:
        break;
    }
  }

  private void sendMediaStreamChanged(
      Meeting meeting, UserPrincipal currentUser, MediaType mediaType, boolean active) {
    eventDispatcher.sendToUserExchange(
        meeting.getParticipants().stream().map(Participant::getUserId).distinct().toList(),
        MeetingMediaStreamChanged.create()
            .meetingId(UUID.fromString(meeting.getId()))
            .userId(currentUser.getUUID())
            .mediaType(mediaType)
            .active(active)
            .type(EventType.MEETING_MEDIA_STREAM_CHANGED)
            .sentDate(OffsetDateTime.now()));
  }

  @Override
  public void updateAudioStream(
      UUID meetingId, AudioStreamSettingsDto audioStreamSettingsDto, UserPrincipal currentUser) {
    Meeting meeting = validateMeeting(meetingId);
    Participant participant =
        validateAndGetParticipant(meeting, audioStreamSettingsDto.getUserToModerate(), currentUser);
    validateModeratorAction(
        participant.getUserId(), meeting, currentUser, audioStreamSettingsDto.isEnabled());

    boolean enabled = audioStreamSettingsDto.isEnabled();

    // the flag is what the client declared, so a moderator mute is enforced even when it is off
    if (!participant.getUserId().equals(currentUser.getId())) {
      videoServerService.muteAudioStream(participant.getUserId(), meetingId.toString());
    }
    if (participant.hasAudioStreamOn() != enabled) {
      participantRepository.update(participant.audioStreamOn(enabled));
      Optional.ofNullable(audioStreamSettingsDto.getUserToModerate())
          .ifPresentOrElse(
              targetUserId ->
                  eventDispatcher.sendToUserExchange(
                      meeting.getParticipants().stream()
                          .map(Participant::getUserId)
                          .distinct()
                          .toList(),
                      MeetingAudioStreamChanged.create()
                          .meetingId(meetingId)
                          .userId(UUID.fromString(targetUserId))
                          .moderatorId(currentUser.getUUID())
                          .active(enabled)
                          .type(EventType.MEETING_AUDIO_STREAM_CHANGED)
                          .sentDate(OffsetDateTime.now())),
              () ->
                  eventDispatcher.sendToUserExchange(
                      meeting.getParticipants().stream()
                          .map(Participant::getUserId)
                          .distinct()
                          .toList(),
                      MeetingAudioStreamChanged.create()
                          .meetingId(meetingId)
                          .userId(currentUser.getUUID())
                          .active(enabled)
                          .type(EventType.MEETING_AUDIO_STREAM_CHANGED)
                          .sentDate(OffsetDateTime.now())));
    }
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

    boolean handCurrentlyRaised = participant.getHandRaisedAt() != null;
    boolean handShouldBeRaised = handStatusDto.isRaised();

    if (handCurrentlyRaised != handShouldBeRaised) {
      OffsetDateTime dateTime = handShouldBeRaised ? OffsetDateTime.now(clock) : null;
      participantRepository.update(participant.handRaisedAt(dateTime));
      List<Participant> participantsWithHandRaised =
          participantRepository.getHandRaisedByMeetingId(meetingId.toString());
      if (handShouldBeRaised) {
        eventDispatcher.sendToUserExchange(
            meeting.getParticipants().stream().map(Participant::getUserId).distinct().toList(),
            MeetingParticipantHandRaised.create()
                .meetingId(meetingId)
                .userId(currentUser.getUUID())
                .raised(handStatusDto.isRaised())
                .handRaisedAt(dateTime)
                .type(EventType.MEETING_PARTICIPANT_HAND_RAISED)
                .sentDate(OffsetDateTime.now()));
      } else {
        Optional.ofNullable(handStatusDto.getUserToModerate())
            .ifPresentOrElse(
                targetUserId ->
                    eventDispatcher.sendToUserExchange(
                        meeting.getParticipants().stream()
                            .map(Participant::getUserId)
                            .distinct()
                            .toList(),
                        MeetingParticipantHandRaised.create()
                            .meetingId(meetingId)
                            .userId(UUID.fromString(targetUserId))
                            .moderatorId(currentUser.getUUID())
                            .raised(handStatusDto.isRaised())
                            .type(EventType.MEETING_PARTICIPANT_HAND_RAISED)
                            .sentDate(OffsetDateTime.now())),
                () ->
                    eventDispatcher.sendToUserExchange(
                        meeting.getParticipants().stream()
                            .map(Participant::getUserId)
                            .distinct()
                            .toList(),
                        MeetingParticipantHandRaised.create()
                            .meetingId(meetingId)
                            .userId(currentUser.getUUID())
                            .raised(handStatusDto.isRaised())
                            .type(EventType.MEETING_PARTICIPANT_HAND_RAISED)
                            .sentDate(OffsetDateTime.now())));
      }
      eventDispatcher.sendToUserExchange(
          meeting.getParticipants().stream().map(Participant::getUserId).distinct().toList(),
          MeetingParticipantHandRaisedList.create()
              .meetingId(meetingId)
              .participants(
                  participantsWithHandRaised.stream()
                      .map(Participant::getUserId)
                      .map(UUID::fromString)
                      .toList())
              .type(EventType.MEETING_PARTICIPANT_HAND_RAISED_LIST)
              .sentDate(OffsetDateTime.now()));
    }
  }

  @Override
  public void clear(UUID meetingId) {
    participantRepository.clear(meetingId.toString());
  }

  @Override
  public Optional<Participant> getByQueueId(UUID queueId) {
    return participantRepository.getByQueueId(queueId.toString());
  }

  @Override
  public Participant updateParticipantQueueId(UUID userId, UUID meetingId, UUID newQueueId) {
    Optional<Participant> participant =
        participantRepository.getById(meetingId.toString(), userId.toString());
    if (participant.isPresent()) {
      return participantRepository.update(participant.get().queueId(newQueueId.toString()));
    } else {
      throw new NotFoundException(
          String.format("Participant '%s' not found in meeting '%s'", userId, meetingId));
    }
  }
}
