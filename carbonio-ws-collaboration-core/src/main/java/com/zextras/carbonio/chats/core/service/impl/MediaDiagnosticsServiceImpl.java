// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.service.MediaDiagnosticsService;
import com.zextras.carbonio.chats.core.service.ParticipantService;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.MediaDiagnosticEventDto;
import com.zextras.carbonio.chats.model.MediaDiagnosticsDto;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response.Status;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@Singleton
public class MediaDiagnosticsServiceImpl implements MediaDiagnosticsService {

  public static final int MAX_EVENTS = 200;
  public static final Duration MIN_CALL_INTERVAL = Duration.ofSeconds(1);
  public static final int MAX_LINE_BYTES = 2048;
  private static final long RATE_LIMITED_USERS_LIMIT = 100_000;
  private static final Pattern UNPRINTABLE =
      Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");

  private final ParticipantService participantService;
  private final ObjectMapper objectMapper;
  private final Cache<String, Boolean> recentCallers;

  @Inject
  public MediaDiagnosticsServiceImpl(
      ParticipantService participantService, ObjectMapper objectMapper, Clock clock) {
    this.participantService = participantService;
    this.objectMapper = objectMapper;
    this.recentCallers =
        Caffeine.newBuilder()
            .expireAfterWrite(MIN_CALL_INTERVAL)
            .maximumSize(RATE_LIMITED_USERS_LIMIT)
            .ticker(() -> TimeUnit.MILLISECONDS.toNanos(clock.millis()))
            .executor(Runnable::run)
            .build();
  }

  @Override
  public void log(UUID meetingId, MediaDiagnosticsDto diagnostics, UserPrincipal currentUser) {
    if (diagnostics.getEvents().size() > MAX_EVENTS) {
      throw new ClientErrorException(
          String.format("More than %d media diagnostic events", MAX_EVENTS),
          Status.REQUEST_ENTITY_TOO_LARGE);
    }
    if (recentCallers.asMap().putIfAbsent(currentUser.getId(), Boolean.TRUE) != null) {
      throw new ClientErrorException(
          "Media diagnostics sent less than a second ago", Status.TOO_MANY_REQUESTS);
    }
    participantService.validateCurrentOrRecentParticipant(meetingId, currentUser);
    diagnostics
        .getEvents()
        .forEach(event -> ChatsLogger.info(line(meetingId, currentUser.getId(), event)));
  }

  private String line(UUID meetingId, String userId, MediaDiagnosticEventDto event) {
    String line =
        String.format(
            "media-diag meeting=%s user=%s ts=%s kind=%s data=%s",
            meetingId, userId, event.getTs(), event.getKind(), compactJson(event));
    return truncate(UNPRINTABLE.matcher(line).replaceAll(""), MAX_LINE_BYTES);
  }

  private String compactJson(MediaDiagnosticEventDto event) {
    try {
      return objectMapper.writeValueAsString(event.getData());
    } catch (JsonProcessingException e) {
      return "\"unserializable\"";
    }
  }

  private static String truncate(String line, int maxBytes) {
    int bytes = 0;
    int end = 0;
    while (end < line.length()) {
      int codePoint = line.codePointAt(end);
      int size = codePoint < 0x80 ? 1 : codePoint < 0x800 ? 2 : codePoint < 0x10000 ? 3 : 4;
      if (bytes + size > maxBytes) {
        break;
      }
      bytes += size;
      end += Character.charCount(codePoint);
    }
    return line.substring(0, end);
  }
}
