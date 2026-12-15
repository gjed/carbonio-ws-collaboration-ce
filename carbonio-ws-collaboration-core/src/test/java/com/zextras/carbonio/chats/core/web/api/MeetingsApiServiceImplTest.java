// SPDX-FileCopyrightText: 2025 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.web.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.chats.api.MeetingsApiService;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.data.type.CarbonioAttribute;
import com.zextras.carbonio.chats.core.data.type.JoinStatus;
import com.zextras.carbonio.chats.core.data.type.UserType;
import com.zextras.carbonio.chats.core.exception.EventDispatcherException;
import com.zextras.carbonio.chats.core.exception.ForbiddenException;
import com.zextras.carbonio.chats.core.exception.NotFoundException;
import com.zextras.carbonio.chats.core.exception.UnauthorizedException;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConnection;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerMonitor;
import com.zextras.carbonio.chats.core.service.MediaDiagnosticsService;
import com.zextras.carbonio.chats.core.service.MeetingService;
import com.zextras.carbonio.chats.core.service.ParticipantService;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.MediaConnectionDto;
import com.zextras.carbonio.chats.model.MediaDiagnosticEventDto;
import com.zextras.carbonio.chats.model.MediaDiagnosticsDto;
import com.zextras.carbonio.chats.model.NewMeetingDataDto;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@UnitTest
class MeetingsApiServiceImplTest {

  private final MeetingsApiService meetingsApiService;
  private final MeetingService meetingService;
  private final ParticipantService participantService;
  private final SecurityContext securityContext;
  private final VideoServerMonitor videoServerMonitor;
  private final MediaDiagnosticsService mediaDiagnosticsService;
  private UUID user1Id;
  private UUID roomId;
  private UUID meetingId;
  private UserPrincipal user1;

  public MeetingsApiServiceImplTest() {
    this.securityContext = mock(SecurityContext.class);
    this.meetingService = mock(MeetingService.class);
    this.participantService = mock(ParticipantService.class);
    this.videoServerMonitor = mock(VideoServerMonitor.class);
    this.mediaDiagnosticsService = mock(MediaDiagnosticsService.class);
    this.meetingsApiService =
        new MeetingsApiServiceImpl(
            meetingService, participantService, videoServerMonitor, mediaDiagnosticsService);
  }

  @BeforeEach
  void init() {
    user1Id = UUID.randomUUID();

    user1 =
        UserPrincipal.create(user1Id)
            .userType(UserType.INTERNAL)
            .carbonioAttributes(
                Map.of(
                    CarbonioAttribute.WSC_VIDEO_CALL_ENABLED.getValue(),
                    "TRUE",
                    CarbonioAttribute.WSC_RECORDING_ENABLED.getValue(),
                    "TRUE"));

    roomId = UUID.randomUUID();
    meetingId = UUID.randomUUID();
  }

  @AfterEach
  void afterEach() {
    reset(meetingService, participantService, securityContext, videoServerMonitor);
  }

  @Test
  void cannotCreateWithoutRoomId() throws Exception {
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    Response response =
        meetingsApiService.createMeeting(NewMeetingDataDto.create(), securityContext);

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
  }

  @Test
  void authenticatedUserCreateMeeting() throws Exception {
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    Response response =
        meetingsApiService.createMeeting(
            NewMeetingDataDto.create().roomId(roomId), securityContext);

    assertEquals(Status.OK.getStatusCode(), response.getStatus());
  }

  @Test
  void authenticatedUserDeleteMeeting() throws Exception {
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    Response response = meetingsApiService.deleteMeeting(meetingId, securityContext);

    assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
  }

  @Test
  void authenticatedUserStartMeeting() throws Exception {
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    Response response = meetingsApiService.startMeeting(meetingId, securityContext);

    assertEquals(Status.OK.getStatusCode(), response.getStatus());
  }

  @Test
  void authenticatedUserStopMeeting() throws Exception {
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    Response response = meetingsApiService.stopMeeting(meetingId, securityContext);

    assertEquals(Status.OK.getStatusCode(), response.getStatus());
  }

  @Test
  void authenticatedUserJoinMeeting() throws Exception {
    when(securityContext.getUserPrincipal()).thenReturn(user1);
    when(participantService.insertMeetingParticipant(meetingId, user1))
        .thenReturn(JoinStatus.ACCEPTED);

    Response response = meetingsApiService.joinMeeting(meetingId, securityContext);

    assertEquals(Status.OK.getStatusCode(), response.getStatus());
  }

  @Test
  void authenticatedUserWithFeatureDisabledCannotStartMeeting() {
    user1.carbonioAttributes(Map.of(CarbonioAttribute.WSC_VIDEO_CALL_ENABLED.getValue(), "FALSE"));
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    assertThrows(
        ForbiddenException.class,
        () -> meetingsApiService.startMeeting(meetingId, securityContext));
  }

  @Test
  void authenticatedUserWithFeatureDisabledCannotJoinMeeting() {
    user1.carbonioAttributes(Map.of(CarbonioAttribute.WSC_VIDEO_CALL_ENABLED.getValue(), "FALSE"));
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    assertThrows(
        ForbiddenException.class, () -> meetingsApiService.joinMeeting(meetingId, securityContext));
  }

  @Test
  void messageBrokerDownBlocksJoinMeeting() {
    doThrow(new EventDispatcherException("Message broker is down"))
        .when(videoServerMonitor)
        .checkAvailability();
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    assertThrows(
        EventDispatcherException.class,
        () -> meetingsApiService.joinMeeting(meetingId, securityContext));
  }

  @Test
  void messageBrokerDownBlocksStartMeeting() {
    doThrow(new EventDispatcherException("Message broker is down"))
        .when(videoServerMonitor)
        .checkAvailability();
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    assertThrows(
        EventDispatcherException.class,
        () -> meetingsApiService.startMeeting(meetingId, securityContext));
  }

  @Test
  void messageBrokerDownBlocksUpdateAudioStream() {
    doThrow(new EventDispatcherException("Message broker is down"))
        .when(videoServerMonitor)
        .checkAvailability();
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    assertThrows(
        EventDispatcherException.class,
        () ->
            meetingsApiService.updateAudioStream(
                meetingId,
                com.zextras.carbonio.chats.model.AudioStreamSettingsDto.create().enabled(false),
                securityContext));
  }

  @Test
  void messageBrokerDownBlocksUpdateHandStatus() {
    doThrow(new EventDispatcherException("Message broker is down"))
        .when(videoServerMonitor)
        .checkAvailability();
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    assertThrows(
        EventDispatcherException.class,
        () ->
            meetingsApiService.updateHandStatus(
                meetingId,
                com.zextras.carbonio.chats.model.HandStatusDto.create().raised(false),
                securityContext));
  }

  @Test
  void getMediaConnection_returnsThePathAndTokenOfTheParticipant() throws Exception {
    when(securityContext.getUserPrincipal()).thenReturn(user1);
    when(participantService.getMediaConnection(meetingId, user1))
        .thenReturn(new VideoServerConnection("/services/videoserver", "fixture-token"));

    Response response = meetingsApiService.getMediaConnection(meetingId, securityContext);

    assertEquals(Status.OK.getStatusCode(), response.getStatus());
    assertEquals(
        MediaConnectionDto.create().path("/services/videoserver").token("fixture-token"),
        response.getEntity());
  }

  @Test
  void getMediaConnection_withoutAUser_isUnauthorized() {
    when(securityContext.getUserPrincipal()).thenReturn(null);

    assertThrows(
        UnauthorizedException.class,
        () -> meetingsApiService.getMediaConnection(meetingId, securityContext));
    verifyNoInteractions(participantService);
  }

  @Test
  void getMediaConnection_whileNoVideoServerIsReachable_failsWithoutAToken() {
    doThrow(new VideoServerException("No video server is reachable from this instance"))
        .when(videoServerMonitor)
        .checkAvailability();
    when(securityContext.getUserPrincipal()).thenReturn(user1);

    assertThrows(
        VideoServerException.class,
        () -> meetingsApiService.getMediaConnection(meetingId, securityContext));
    verifyNoInteractions(participantService);
  }

  @Test
  void getMediaConnection_forANonParticipant_isNotFound() {
    when(securityContext.getUserPrincipal()).thenReturn(user1);
    when(participantService.getMediaConnection(meetingId, user1))
        .thenThrow(new NotFoundException("not a participant"));

    assertThrows(
        NotFoundException.class,
        () -> meetingsApiService.getMediaConnection(meetingId, securityContext));
  }

  @Test
  void sendMediaDiagnostics_logsThemAndAnswersNoContent() throws Exception {
    when(securityContext.getUserPrincipal()).thenReturn(user1);
    MediaDiagnosticsDto diagnostics =
        MediaDiagnosticsDto.create()
            .events(List.of(MediaDiagnosticEventDto.create().ts(1L).kind("disconnected")));

    Response response =
        meetingsApiService.sendMediaDiagnostics(meetingId, diagnostics, securityContext);

    assertEquals(Status.NO_CONTENT.getStatusCode(), response.getStatus());
    assertNull(response.getEntity());
    verify(mediaDiagnosticsService).log(meetingId, diagnostics, user1);
  }

  @Test
  void sendMediaDiagnostics_withoutAUser_isUnauthorized() {
    when(securityContext.getUserPrincipal()).thenReturn(null);

    assertThrows(
        UnauthorizedException.class,
        () ->
            meetingsApiService.sendMediaDiagnostics(
                meetingId, MediaDiagnosticsDto.create(), securityContext));
    verifyNoInteractions(mediaDiagnosticsService);
  }
}
