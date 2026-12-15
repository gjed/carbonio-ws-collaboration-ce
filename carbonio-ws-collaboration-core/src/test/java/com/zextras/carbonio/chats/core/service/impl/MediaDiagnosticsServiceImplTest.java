// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.exception.NotFoundException;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.service.ParticipantService;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.MediaDiagnosticEventDto;
import com.zextras.carbonio.chats.model.MediaDiagnosticsDto;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response.Status;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

@UnitTest
class MediaDiagnosticsServiceImplTest {

  private static final UUID MEETING = UUID.fromString("7d0ab8c2-4b0e-4f55-9f0e-6f6b4b2f5a11");
  private static final UUID USER = UUID.fromString("3c5e4a2b-1d9f-4e7a-8b6c-0a1b2c3d4e5f");
  private static final Instant NOW = Instant.parse("2026-12-15T09:00:00Z");

  private final ParticipantService participantService = mock(ParticipantService.class);
  private final Clock clock = mock(Clock.class);
  private final MediaDiagnosticsServiceImpl service =
      new MediaDiagnosticsServiceImpl(participantService, new ObjectMapper(), clock);
  private final UserPrincipal user = UserPrincipal.create(USER);
  private ListAppender<ILoggingEvent> logs;

  @BeforeEach
  void captureLogs() {
    at(NOW);
    logs = new ListAppender<>();
    logs.start();
    ((Logger) LoggerFactory.getLogger(ChatsLogger.class)).addAppender(logs);
  }

  @AfterEach
  void stopCapturingLogs() {
    ((Logger) LoggerFactory.getLogger(ChatsLogger.class)).detachAppender(logs);
  }

  private void at(Instant instant) {
    when(clock.millis()).thenReturn(instant.toEpochMilli());
  }

  private static MediaDiagnosticEventDto event(long ts, String kind, Map<String, Object> data) {
    return MediaDiagnosticEventDto.create().ts(ts).kind(kind).data(data);
  }

  private static MediaDiagnosticsDto batch(MediaDiagnosticEventDto... events) {
    return MediaDiagnosticsDto.create().events(new ArrayList<>(List.of(events)));
  }

  private List<String> diagnosticLines() {
    return logs.list.stream()
        .filter(line -> line.getFormattedMessage().startsWith("media-diag "))
        .peek(line -> assertEquals(Level.INFO, line.getLevel()))
        .map(ILoggingEvent::getFormattedMessage)
        .toList();
  }

  @Test
  @DisplayName("Each event of a participant is one INFO line, in order")
  void participantEvents_areLoggedOneLineEach() {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("reason", "SIGNAL_CLOSE");
    data.put("attempt", 2);
    data.put("tracks", List.of("mic", "cam"));

    service.log(
        MEETING,
        batch(
            event(1765789200000L, "disconnected", data),
            event(1765789200500L, "reconnected", Map.of())),
        user);

    verify(participantService).validateCurrentOrRecentParticipant(MEETING, user);
    assertEquals(
        List.of(
            "media-diag meeting="
                + MEETING
                + " user="
                + USER
                + " ts=1765789200000 kind=disconnected"
                + " data={\"reason\":\"SIGNAL_CLOSE\",\"attempt\":2,\"tracks\":[\"mic\",\"cam\"]}",
            "media-diag meeting="
                + MEETING
                + " user="
                + USER
                + " ts=1765789200500 kind=reconnected data={}"),
        diagnosticLines());
  }

  @Test
  @DisplayName("Control, format and line-separator characters never reach the log line")
  void unprintableCharacters_areStripped() {
    service.log(
        MEETING,
        batch(
            event(
                1L,
                "kind\r\nmedia-diag forged\u0007",
                Map.of("text", "a\u0085b\u2028c\u202Ed\u200Be\uFEFF"))),
        user);

    assertEquals(
        List.of(
            "media-diag meeting="
                + MEETING
                + " user="
                + USER
                + " ts=1 kind=kindmedia-diag forged data={\"text\":\"abcde\"}"),
        diagnosticLines());
  }

  @Test
  @DisplayName("A line is cut at 2 KiB of UTF-8 without splitting a character")
  void longLine_isCutAt2KiB() {
    service.log(MEETING, batch(event(1L, "big", Map.of("text", "\u00E9".repeat(3000)))), user);

    String line = diagnosticLines().get(0);
    int bytes = line.getBytes(StandardCharsets.UTF_8).length;
    assertTrue(bytes <= MediaDiagnosticsServiceImpl.MAX_LINE_BYTES, "length " + bytes);
    assertTrue(bytes >= MediaDiagnosticsServiceImpl.MAX_LINE_BYTES - 1, "length " + bytes);
    assertTrue(line.endsWith("\u00E9"));
  }

  @Test
  @DisplayName("More than 200 events are too large: nothing is logged, nobody is looked up")
  void moreThan200Events_isTooLarge() {
    MediaDiagnosticsDto tooMany =
        MediaDiagnosticsDto.create()
            .events(
                IntStream.rangeClosed(0, MediaDiagnosticsServiceImpl.MAX_EVENTS)
                    .mapToObj(i -> event(i, "e", Map.of()))
                    .toList());

    ClientErrorException error =
        assertThrows(ClientErrorException.class, () -> service.log(MEETING, tooMany, user));

    assertEquals(Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), error.getResponse().getStatus());
    assertTrue(diagnosticLines().isEmpty());
    verifyNoInteractions(participantService);
  }

  @Test
  @DisplayName("200 events are accepted")
  void exactly200Events_areAccepted() {
    MediaDiagnosticsDto full =
        MediaDiagnosticsDto.create()
            .events(
                IntStream.range(0, MediaDiagnosticsServiceImpl.MAX_EVENTS)
                    .mapToObj(i -> event(i, "e", Map.of()))
                    .toList());

    service.log(MEETING, full, user);

    assertEquals(MediaDiagnosticsServiceImpl.MAX_EVENTS, diagnosticLines().size());
  }

  @Test
  @DisplayName("A second call within a second is too many requests, one a second later is fine")
  void secondCallWithinASecond_isTooManyRequests() {
    service.log(MEETING, batch(event(1L, "first", Map.of())), user);

    at(NOW.plus(MediaDiagnosticsServiceImpl.MIN_CALL_INTERVAL).minusMillis(1));
    ClientErrorException error =
        assertThrows(
            ClientErrorException.class,
            () -> service.log(MEETING, batch(event(2L, "second", Map.of())), user));
    assertEquals(Status.TOO_MANY_REQUESTS.getStatusCode(), error.getResponse().getStatus());

    at(NOW.plus(MediaDiagnosticsServiceImpl.MIN_CALL_INTERVAL));
    service.log(MEETING, batch(event(3L, "third", Map.of())), user);

    assertEquals(2, diagnosticLines().size());
    assertTrue(diagnosticLines().get(1).contains("kind=third"));
  }

  @Test
  @DisplayName("The limit is per user")
  void otherUser_isNotLimited() {
    service.log(MEETING, batch(event(1L, "first", Map.of())), user);
    service.log(
        MEETING, batch(event(1L, "other", Map.of())), UserPrincipal.create(UUID.randomUUID()));

    assertEquals(2, diagnosticLines().size());
  }

  @Test
  @DisplayName("Someone who is not a current or recent participant gets not found, nothing logged")
  void notAParticipant_isNotFound() {
    doThrow(new NotFoundException("not a participant"))
        .when(participantService)
        .validateCurrentOrRecentParticipant(any(), any());

    assertThrows(
        NotFoundException.class, () -> service.log(MEETING, batch(event(1L, "e", Map.of())), user));

    assertTrue(diagnosticLines().isEmpty());
  }
}
