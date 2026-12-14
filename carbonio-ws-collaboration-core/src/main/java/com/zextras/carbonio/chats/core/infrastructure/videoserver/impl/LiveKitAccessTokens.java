// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConfig;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

@Singleton
public class LiveKitAccessTokens {

  public static final Duration PARTICIPANT_TOKEN_TTL = Duration.ofMinutes(5);
  public static final Duration SERVICE_TOKEN_TTL = Duration.ofMinutes(1);
  public static final List<String> PUBLISH_SOURCES =
      List.of("camera", "microphone", "screen_share");

  private static final String HMAC_SHA256 = "HmacSHA256";
  private static final String HEADER = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
  private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();

  private final VideoServerConfig videoServerConfig;
  private final ObjectMapper objectMapper;
  private final Clock clock;

  @Inject
  public LiveKitAccessTokens(
      VideoServerConfig videoServerConfig, ObjectMapper objectMapper, Clock clock) {
    this.videoServerConfig = videoServerConfig;
    this.objectMapper = objectMapper;
    this.clock = clock;
  }

  public LiveKitApiKey apiKey() {
    return videoServerConfig
        .getApiKey()
        .flatMap(
            key -> videoServerConfig.getApiSecret().map(secret -> new LiveKitApiKey(key, secret)))
        .orElseThrow(
            () -> new VideoServerException("The videoserver API key pair is not configured"));
  }

  public String participantToken(String identity, String room) {
    Map<String, Object> video = new LinkedHashMap<>();
    video.put("room", room);
    video.put("roomJoin", true);
    video.put("canSubscribe", true);
    video.put("canPublish", true);
    video.put("canPublishSources", PUBLISH_SOURCES);
    video.put("canPublishData", false);
    video.put("canUpdateOwnMetadata", false);
    return sign(apiKey(), identity, video, PARTICIPANT_TOKEN_TTL);
  }

  public String roomCreateToken(LiveKitApiKey apiKey) {
    return sign(apiKey, null, Map.of("roomCreate", true), SERVICE_TOKEN_TTL);
  }

  public String roomAdminToken(LiveKitApiKey apiKey, String room) {
    Map<String, Object> video = new LinkedHashMap<>();
    video.put("room", room);
    video.put("roomAdmin", true);
    return sign(apiKey, null, video, SERVICE_TOKEN_TTL);
  }

  private String sign(
      LiveKitApiKey apiKey, String identity, Map<String, Object> video, Duration ttl) {
    long now = Instant.now(clock).getEpochSecond();
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", apiKey.key());
    if (identity != null) {
      claims.put("sub", identity);
    }
    claims.put("nbf", now);
    claims.put("exp", now + ttl.toSeconds());
    claims.put("video", video);
    try {
      String unsigned =
          encode(HEADER.getBytes(StandardCharsets.UTF_8))
              + "."
              + encode(objectMapper.writeValueAsBytes(claims));
      Mac mac = Mac.getInstance(HMAC_SHA256);
      mac.init(new SecretKeySpec(apiKey.secret().getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
      return unsigned + "." + encode(mac.doFinal(unsigned.getBytes(StandardCharsets.UTF_8)));
    } catch (JsonProcessingException | GeneralSecurityException e) {
      throw new VideoServerException("Unable to sign a videoserver access token", e);
    }
  }

  private static String encode(byte[] bytes) {
    return BASE64_URL.encodeToString(bytes);
  }
}
