// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.async.model.EventType;
import com.zextras.carbonio.async.model.MeetingCreated;
import com.zextras.carbonio.async.model.MeetingDeclined;
import com.zextras.carbonio.async.model.MeetingDeleted;
import com.zextras.carbonio.async.model.MeetingStarted;
import com.zextras.carbonio.async.model.MeetingStopped;
import com.zextras.carbonio.chats.core.data.entity.Meeting;
import com.zextras.carbonio.chats.core.data.entity.Participant;
import com.zextras.carbonio.chats.core.data.entity.Room;
import com.zextras.carbonio.chats.core.data.entity.Subscription;
import com.zextras.carbonio.chats.core.data.type.MeetingType;
import com.zextras.carbonio.chats.core.exception.ConflictException;
import com.zextras.carbonio.chats.core.exception.ForbiddenException;
import com.zextras.carbonio.chats.core.exception.NotFoundException;
import com.zextras.carbonio.chats.core.infrastructure.event.EventDispatcher;
import com.zextras.carbonio.chats.core.infrastructure.messaging.MessageDispatcher;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerService;
import com.zextras.carbonio.chats.core.mapper.MeetingMapper;
import com.zextras.carbonio.chats.core.repository.MeetingRepository;
import com.zextras.carbonio.chats.core.service.MeetingService;
import com.zextras.carbonio.chats.core.service.MembersService;
import com.zextras.carbonio.chats.core.service.ParticipantService;
import com.zextras.carbonio.chats.core.service.RoomService;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.MeetingDto;
import com.zextras.carbonio.chats.model.MeetingTypeDto;
import com.zextras.carbonio.chats.model.RoomDto;
import com.zextras.carbonio.chats.model.RoomTypeDto;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

@Singleton
public class MeetingServiceImpl implements MeetingService {

  private final MeetingRepository meetingRepository;
  private final MeetingMapper meetingMapper;
  protected final RoomService roomService;
  protected final MembersService membersService;
  private final ParticipantService participantService;
  private final VideoServerService videoServerService;
  protected final EventDispatcher eventDispatcher;
  protected final Clock clock;
  private final MessageDispatcher messageDispatcher;

  @Inject
  public MeetingServiceImpl(
      MeetingRepository meetingRepository,
      MeetingMapper meetingMapper,
      RoomService roomService,
      MembersService membersService,
      ParticipantService participantService,
      VideoServerService videoServerService,
      EventDispatcher eventDispatcher,
      Clock clock,
      MessageDispatcher messageDispatcher) {
    this.meetingRepository = meetingRepository;
    this.meetingMapper = meetingMapper;
    this.roomService = roomService;
    this.membersService = membersService;
    this.participantService = participantService;
    this.videoServerService = videoServerService;
    this.eventDispatcher = eventDispatcher;
    this.clock = clock;
    this.messageDispatcher = messageDispatcher;
  }

  @Override
  public MeetingDto createMeeting(
      UserPrincipal user,
      String name,
      MeetingTypeDto meetingTypeDto,
      UUID roomId,
      OffsetDateTime expiration) {
    Room room = roomService.getRoomAndValidateUser(roomId, user, false);
    validateRoomMeeting(room.getId(), room.getMeetingId());

    Meeting meeting = createNewMeeting(name, meetingTypeDto, roomId.toString());
    roomService.setMeetingIntoRoom(room, meeting);
    eventDispatcher.sendToUserExchange(
        room.getSubscriptions().stream().map(Subscription::getUserId).toList(),
        MeetingCreated.create()
            .meetingId(UUID.fromString(meeting.getId()))
            .roomId(UUID.fromString(room.getId()))
            .type(EventType.MEETING_CREATED)
            .sentDate(OffsetDateTime.now(clock)));

    return meetingMapper.ent2dto(meeting);
  }

  private void validateRoomMeeting(String roomId, String meetingId) {
    if (meetingId != null) {
      throw new ConflictException(
          String.format("Room %s has already an associated meeting", roomId));
    }
  }

  private Meeting createNewMeeting(String name, MeetingTypeDto meetingTypeDto, String roomId) {
    return meetingRepository.insert(
        Meeting.create()
            .id(UUID.randomUUID().toString())
            .name(name)
            .meetingType(MeetingType.valueOf(meetingTypeDto.toString().toUpperCase()))
            .active(false)
            .roomId(roomId));
  }

  @Override
  public MeetingDto startMeeting(UserPrincipal user, UUID meetingId) {
    Meeting meeting = validateMeeting(meetingId);
    RoomDto room = roomService.getRoomById(UUID.fromString(meeting.getRoomId()), user);
    if (Boolean.TRUE.equals(meeting.getActive())) {
      return meetingMapper.ent2dto(meeting);
    }

    Meeting updatedMeeting = activateMeeting(meeting);

    notifyMeetingStarted(user, room, updatedMeeting);

    return meetingMapper.ent2dto(updatedMeeting);
  }

  @Override
  public MeetingDto stopMeeting(UserPrincipal user, UUID meetingId) {
    Meeting meeting = validateMeeting(meetingId);
    OffsetDateTime startedAt = meeting.getStartedAt();
    String sessionRoom = meeting.getSessionRoom();

    Meeting updatedMeeting = deactivateMeeting(user.getId(), meeting);
    List<String> extraReceivers = meetingStoppedExtraReceivers(meeting);

    try {
      roomService
          .getRoom(UUID.fromString(updatedMeeting.getRoomId()))
          .ifPresent(
              room -> {
                notifyMeetingStopped(updatedMeeting, room, extraReceivers);
                notifyMeetingStoppedForOneToOneMeeting(room, user.getId(), startedAt);
                cleanUpRoomMembers(room);
              });
    } finally {
      videoServerService.stopMeeting(meeting.getId(), sessionRoom);
    }

    return meetingMapper.ent2dto(updatedMeeting);
  }

  @Override
  public void declineMeeting(UUID meetingId, UserPrincipal currentUser) {
    Meeting meeting = validateMeeting(meetingId);
    Room room =
        roomService.getRoomAndValidateUser(
            UUID.fromString(meeting.getRoomId()), currentUser, false);
    List<String> participantUserIds = participantUserIds(meeting);
    eventDispatcher.sendToUserExchange(
        participantUserIds,
        MeetingDeclined.create()
            .meetingId(UUID.fromString(meeting.getId()))
            .userId(UUID.fromString(currentUser.getId()))
            .type(EventType.MEETING_DECLINED)
            .sentDate(OffsetDateTime.now()));
    messageDispatcher.sendMeetingDeclined(meeting.getRoomId(), currentUser.getId());
    afterMeetingDeclined(currentUser, room);

    if (room.getType() == RoomTypeDto.ONE_TO_ONE && meeting.getParticipants().size() == 1) {
      String sessionRoom = meeting.getSessionRoom();
      Meeting updatedMeeting = deactivateMeeting(currentUser.getId(), meeting);
      try {
        notifyMeetingStopped(updatedMeeting, room, List.of());
      } finally {
        videoServerService.stopMeeting(meeting.getId(), sessionRoom);
      }
    }
  }

  private void cleanUpRoomMembers(Room room) {
    List<Subscription> subscriptions = room.getSubscriptions();

    if (RoomTypeDto.TEMPORARY.equals(room.getType())) {
      subscriptions.stream()
          .filter(member -> !member.isOwner())
          .forEach(member -> membersService.deleteRoomMember(member.getUserId(), room));
    }

    afterRoomMembersCleanedUp(subscriptions);
  }

  protected Meeting validateMeeting(UUID meetingId) {
    return meetingRepository
        .getById(meetingId.toString())
        .orElseThrow(
            () ->
                new NotFoundException(String.format("Meeting with id '%s' not found", meetingId)));
  }

  private Meeting activateMeeting(Meeting meeting) {
    String sessionRoom = UUID.randomUUID().toString();
    videoServerService.startMeeting(meeting.getId(), sessionRoom);
    meeting.active(true).startedAt(OffsetDateTime.now(clock)).sessionRoom(sessionRoom);
    return meetingRepository.update(meeting);
  }

  private static List<String> participantUserIds(Meeting meeting) {
    return meeting.getParticipants().stream().map(Participant::getUserId).distinct().toList();
  }

  private Meeting deactivateMeeting(String userId, Meeting meeting) {
    beforeMeetingStopped(userId, meeting);
    participantService.clear(UUID.fromString(meeting.getId()));
    meeting.active(false).participants(List.of()).startedAt(null).sessionRoom(null);
    return meetingRepository.update(meeting);
  }

  private void notifyMeetingStarted(UserPrincipal user, RoomDto room, Meeting updatedMeeting) {
    List<String> allReceivers =
        room.getMembers().stream().map(m -> m.getUserId().toString()).toList();

    eventDispatcher.sendToUserExchange(
        allReceivers,
        MeetingStarted.create()
            .meetingId(UUID.fromString(updatedMeeting.getId()))
            .starterUser(user.getUUID())
            .startedAt(updatedMeeting.getStartedAt())
            .type(EventType.MEETING_STARTED)
            .sentDate(OffsetDateTime.now(clock)));

    afterMeetingStarted(user, room, allReceivers);
    notifyMeetingStartedForOneToOneMeeting(user, room);
  }

  private void notifyMeetingStartedForOneToOneMeeting(UserPrincipal user, RoomDto room) {
    if (RoomTypeDto.ONE_TO_ONE.equals(room.getType())) {
      messageDispatcher.sendMeetingStarted(room.getId().toString(), user.getId());
    }
  }

  private void notifyMeetingStopped(
      Meeting updatedMeeting, Room room, List<String> extraReceivers) {
    List<String> receivers =
        extraReceivers.isEmpty()
            ? room.getSubscriptions().stream().map(Subscription::getUserId).toList()
            : Stream.concat(
                    room.getSubscriptions().stream().map(Subscription::getUserId),
                    extraReceivers.stream())
                .distinct()
                .toList();
    eventDispatcher.sendToUserExchange(
        receivers,
        MeetingStopped.create()
            .meetingId(UUID.fromString(updatedMeeting.getId()))
            .type(EventType.MEETING_STOPPED)
            .sentDate(OffsetDateTime.now(clock)));
  }

  private void notifyMeetingStoppedForOneToOneMeeting(
      Room room, String userId, OffsetDateTime startedAt) {
    if (RoomTypeDto.ONE_TO_ONE.equals(room.getType()) && startedAt != null) {
      long duration = Duration.between(startedAt, OffsetDateTime.now(clock)).toSeconds();
      messageDispatcher.sendMeetingEnded(room.getId(), userId, startedAt, duration);
    }
  }

  @Override
  public List<MeetingDto> getMeetings(UserPrincipal currentUser) {
    List<String> roomsIds =
        roomService.getRoomsIds(currentUser).stream().map(UUID::toString).toList();
    List<Meeting> meetings = meetingRepository.getByRoomsIds(roomsIds);
    return meetingMapper.ent2dto(meetings);
  }

  @Override
  public MeetingDto getMeetingById(UUID meetingId, UserPrincipal currentUser) {
    Meeting meeting = validateMeeting(meetingId);
    if (membersService
        .getSubscription(currentUser.getUUID(), UUID.fromString(meeting.getRoomId()))
        .isEmpty()) {
      throw new ForbiddenException(
          String.format(
              "User '%s' hasn't access to the meeting with id '%s'",
              currentUser.getId(), meetingId));
    }
    return meetingMapper.ent2dto(meeting);
  }

  @Override
  public Optional<Meeting> getMeetingEntity(UUID meetingId) {
    return meetingRepository.getById(meetingId.toString());
  }

  @Override
  public Optional<Meeting> getMeetingEntityByRoomId(UUID roomId) {
    return meetingRepository.getByRoomId(roomId.toString());
  }

  @Override
  public MeetingDto getMeetingByRoomId(UUID roomId, UserPrincipal currentUser) {
    roomService.getRoomAndValidateUser(roomId, currentUser, false);
    return meetingMapper.ent2dto(
        getMeetingEntityByRoomId(roomId)
            .orElseThrow(
                () ->
                    new NotFoundException(
                        String.format("Meeting of the room with id '%s' doesn't exist", roomId))));
  }

  @Override
  public void deleteMeetingById(UUID meetingId, UserPrincipal currentUser) {
    Meeting meeting = validateMeeting(meetingId);
    Room room =
        roomService.getRoomAndValidateUser(
            UUID.fromString(meeting.getRoomId()), currentUser, false);
    deleteMeeting(currentUser.getId(), meeting, room);
  }

  @Override
  public void deleteMeeting(String userId, Meeting meeting, Room room) {
    beforeMeetingStopped(userId, meeting);
    videoServerService.stopMeeting(meeting.getId(), meeting.getSessionRoom());
    meetingRepository.delete(meeting);
    eventDispatcher.sendToUserExchange(
        room.getSubscriptions().stream().map(Subscription::getUserId).toList(),
        MeetingDeleted.create()
            .meetingId(UUID.fromString(meeting.getId()))
            .type(EventType.MEETING_DELETED)
            .sentDate(OffsetDateTime.now(clock)));
  }

  @Override
  public void updateMeeting(Meeting updatedMeeting) {
    meetingRepository.update(updatedMeeting);
  }

  protected void beforeMeetingStopped(String userId, Meeting meeting) {}

  protected List<String> meetingStoppedExtraReceivers(Meeting meeting) {
    return List.of();
  }

  protected void afterMeetingStarted(UserPrincipal user, RoomDto room, List<String> receivers) {}

  protected void afterMeetingDeclined(UserPrincipal currentUser, Room room) {}

  protected void afterRoomMembersCleanedUp(List<Subscription> subscriptions) {}
}
