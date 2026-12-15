// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.web.api;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.api.MeetingsApiService;
import com.zextras.carbonio.chats.core.data.type.CarbonioAttribute;
import com.zextras.carbonio.chats.core.data.type.UserType;
import com.zextras.carbonio.chats.core.exception.ForbiddenException;
import com.zextras.carbonio.chats.core.exception.UnauthorizedException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConnection;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerMonitor;
import com.zextras.carbonio.chats.core.service.MediaDiagnosticsService;
import com.zextras.carbonio.chats.core.service.MeetingService;
import com.zextras.carbonio.chats.core.service.ParticipantService;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.AudioStreamSettingsDto;
import com.zextras.carbonio.chats.model.HandStatusDto;
import com.zextras.carbonio.chats.model.JoinMeetingResultDto;
import com.zextras.carbonio.chats.model.JoinStatusDto;
import com.zextras.carbonio.chats.model.KickParticipantDto;
import com.zextras.carbonio.chats.model.MediaConnectionDto;
import com.zextras.carbonio.chats.model.MediaDiagnosticsDto;
import com.zextras.carbonio.chats.model.NewMeetingDataDto;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.SecurityContext;
import java.util.Optional;
import java.util.UUID;

@Singleton
public class MeetingsApiServiceImpl implements MeetingsApiService {

  private final MeetingService meetingService;
  protected final ParticipantService participantService;
  protected final VideoServerMonitor videoServerMonitor;
  private final MediaDiagnosticsService mediaDiagnosticsService;

  @Inject
  public MeetingsApiServiceImpl(
      MeetingService meetingService,
      ParticipantService participantService,
      VideoServerMonitor videoServerMonitor,
      MediaDiagnosticsService mediaDiagnosticsService) {
    this.meetingService = meetingService;
    this.participantService = participantService;
    this.videoServerMonitor = videoServerMonitor;
    this.mediaDiagnosticsService = mediaDiagnosticsService;
  }

  protected static UserPrincipal getCurrentUser(SecurityContext securityContext) {
    return Optional.ofNullable((UserPrincipal) securityContext.getUserPrincipal())
        .orElseThrow(UnauthorizedException::new);
  }

  /**
   * Gets meetings list for authenticated user.
   *
   * @param securityContext security context created by the authentication filter
   *                        {@link SecurityContext}
   * @return a response
   *         {@link Response) with status 200 and the meetings list
   *         {@link com.zextras.carbonio.chats.model.MeetingDto} of
   *         authenticated user in the body
   */
  @Override
  public Response listMeeting(SecurityContext securityContext) {
    return Response.ok()
        .entity(
            meetingService.getMeetings(
                Optional.ofNullable((UserPrincipal) securityContext.getUserPrincipal())
                    .orElseThrow(UnauthorizedException::new)))
        .build();
  }

  /**
   * Gets the requested meeting.
   *
   * @param meetingId       meeting identifier {@link UUID}}
   * @param securityContext security context created by the authentication filter
   *                        {@link SecurityContext}
   * @return a response
   *         {@link Response) with status 200 and the requested meeting
   *         {@link com.zextras.carbonio.chats.model.MeetingDto} in
   *         the body
   */
  @Override
  public Response getMeeting(UUID meetingId, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    return Response.ok().entity(meetingService.getMeetingById(meetingId, currentUser)).build();
  }

  /**
   * @param newMeetingDataDto data form creating a new meeting
   * @param securityContext   security context created by the authentication
   *                          filter {@link SecurityContext}
   * @return a response
   *         {@link Response) with status 200 and the requested meeting
   *         {@link com.zextras.carbonio.chats.model.MeetingDto} in
   *         the body
   */
  @Override
  public Response createMeeting(
      NewMeetingDataDto newMeetingDataDto, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    if (newMeetingDataDto.getRoomId() == null) {
      return Response.status(Status.BAD_REQUEST).build();
    } else {
      return Response.ok(
              meetingService.createMeeting(
                  currentUser,
                  newMeetingDataDto.getName(),
                  newMeetingDataDto.getMeetingType(),
                  newMeetingDataDto.getRoomId(),
                  newMeetingDataDto.getExpiration()))
          .build();
    }
  }

  /**
   * Deletes the requested meeting.
   *
   * @param meetingId       meeting identifier {@link UUID}
   * @param securityContext security context created by the authentication filter
   *                        {@link SecurityContext}
   * @return a response {@link Response) with status 204
   */
  @Override
  public Response deleteMeeting(UUID meetingId, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    meetingService.deleteMeetingById(meetingId, currentUser);
    return Response.status(Status.NO_CONTENT).build();
  }

  /**
   * Allows the authenticated user to join a meeting.
   *
   * @param meetingId       meeting identifier {@link UUID}
   * @param securityContext security context created by the authentication filter
   *                        {@link SecurityContext}
   * @return a response {@link Response) with status 204
   */
  @Override
  public Response joinMeeting(UUID meetingId, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    if (!currentUser.hasEnabled(CarbonioAttribute.WSC_VIDEO_CALL_ENABLED)) {
      throw new ForbiddenException("Video call is not enabled for user");
    }
    videoServerMonitor.checkAvailability();
    participantService.insertMeetingParticipant(meetingId, currentUser);
    return Response.status(Status.OK)
        .entity(new JoinMeetingResultDto().status(JoinStatusDto.ACCEPTED))
        .build();
  }

  /**
   * Removes the authenticated user from the meeting.
   *
   * @param meetingId       meeting identifier {@link UUID}
   * @param securityContext security context created by the authentication filter
   *                        {@link SecurityContext}
   * @return a response {@link Response) with status 204
   */
  @Override
  public Response leaveMeeting(UUID meetingId, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    participantService.removeMeetingParticipant(meetingId, currentUser);
    return Response.status(Status.NO_CONTENT).build();
  }

  /**
   * Kicks the specified user out of the meeting. Only a moderator can kick a participant.
   *
   * @param meetingId meeting identifier {@link UUID}
   * @param kickParticipantDto the participant to kick {@link KickParticipantDto}
   * @param securityContext security context created by the authentication filter {@link
   *     SecurityContext}
   * @return a response {@link Response} with status 204
   */
  @Override
  public Response kickMeetingParticipant(
      UUID meetingId, KickParticipantDto kickParticipantDto, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    if (UserType.GUEST.equals(currentUser.getUserType())) {
      throw new ForbiddenException();
    }
    participantService.kickMeetingParticipant(
        meetingId, kickParticipantDto.getUserToModerate(), currentUser);
    return Response.status(Status.NO_CONTENT).build();
  }

  /**
   * Starts the meeting on the videoserver
   *
   * @param meetingId       meeting identifier {@link UUID}
   * @param securityContext security context created by the authentication filter
   *                        {@link SecurityContext}
   * @return a response
   *         {@link Response) with status 200 and the updated meeting
   *         {@link com.zextras.carbonio.chats.model.MeetingDto} in
   *         the body
   */
  @Override
  public Response startMeeting(UUID meetingId, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    if (UserType.GUEST.equals(currentUser.getUserType())) {
      throw new ForbiddenException();
    }
    if (!currentUser.hasEnabled(CarbonioAttribute.WSC_VIDEO_CALL_ENABLED)) {
      throw new ForbiddenException("Video call is not enabled for user");
    }
    videoServerMonitor.checkAvailability();
    return Response.status(Status.OK)
        .entity(meetingService.startMeeting(currentUser, meetingId))
        .build();
  }

  /**
   * Stops the meeting on the videoserver
   *
   * @param meetingId       meeting identifier {@link UUID}
   * @param securityContext security context created by the authentication filter
   *                        {@link SecurityContext}
   * @return a response
   *         {@link Response) with status 200 and the updated meeting
   *         {@link com.zextras.carbonio.chats.model.MeetingDto} in
   *         the body
   */
  @Override
  public Response stopMeeting(UUID meetingId, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    return Response.status(Status.OK)
        .entity(meetingService.stopMeeting(currentUser, meetingId))
        .build();
  }

  /**
   * Updates the audio stream status in the meeting for the current session
   *
   * @param meetingId              meeting identifier {@link UUID}
   * @param audioStreamSettingsDto user settings request to update the audio
   *                               stream status
   * @param securityContext        security context created by the authentication
   *                               filter {@link SecurityContext}
   * @return a response {@link Response) with status 204
   */
  @Override
  public Response updateAudioStream(
      UUID meetingId,
      AudioStreamSettingsDto audioStreamSettingsDto,
      SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    videoServerMonitor.checkAvailability();
    participantService.updateAudioStream(meetingId, audioStreamSettingsDto, currentUser);
    return Response.status(Status.NO_CONTENT).build();
  }

  @Override
  public Response getMediaConnection(UUID meetingId, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    videoServerMonitor.checkAvailability();
    VideoServerConnection connection =
        participantService.getMediaConnection(meetingId, currentUser);
    return Response.status(Status.OK)
        .entity(MediaConnectionDto.create().path(connection.path()).token(connection.token()))
        .build();
  }

  @Override
  public Response sendMediaDiagnostics(
      UUID meetingId, MediaDiagnosticsDto mediaDiagnosticsDto, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    mediaDiagnosticsService.log(meetingId, mediaDiagnosticsDto, currentUser);
    return Response.noContent().build();
  }

  @Override
  public Response updateHandStatus(
      UUID meetingId, HandStatusDto handStatusDto, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    videoServerMonitor.checkAvailability();
    participantService.updateHandStatus(meetingId, handStatusDto, currentUser);
    return Response.status(Status.NO_CONTENT).build();
  }

  @Override
  public Response declineMeeting(UUID meetingId, SecurityContext securityContext) {
    UserPrincipal currentUser = getCurrentUser(securityContext);
    meetingService.declineMeeting(meetingId, currentUser);
    return Response.noContent().build();
  }
}
