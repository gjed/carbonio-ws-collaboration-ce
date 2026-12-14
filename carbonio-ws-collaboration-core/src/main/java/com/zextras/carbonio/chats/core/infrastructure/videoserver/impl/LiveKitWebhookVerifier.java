// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.exception.UnauthorizedException;
import jakarta.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Verifies LiveKit webhooks as LiveKit's own receiver does (protocol webhook/verifier.go). */
@Singleton
public class LiveKitWebhookVerifier {

  static final Duration LEEWAY = Duration.ofMinutes(1);

  private static final String HMAC_SHA256 = "HmacSHA256";

  private final LiveKitAccessTokens accessTokens;
  private final ObjectMapper objectMapper;
  private final Clock clock;

  @Inject
  public LiveKitWebhookVerifier(
      LiveKitAccessTokens accessTokens, ObjectMapper objectMapper, Clock clock) {
    this.accessTokens = accessTokens;
    this.objectMapper = objectMapper;
    this.clock = clock;
  }

  /**
   * Accepts the body only when the token is an unexpired HS256 JWT issued by the configured API key,
   * signed with its secret, whose {@code sha256} claim is the base64 SHA-256 of the body.
   *
   * @throws UnauthorizedException otherwise
   */
  public void verify(@Nullable String authorization, byte[] body) {
    if (authorization == null || authorization.isBlank()) {
      throw new UnauthorizedException("no Authorization header");
    }
    String[] parts = authorization.trim().split("\\.", -1);
    if (parts.length != 3) {
      throw new UnauthorizedException("the Authorization header is not a JWT");
    }
    JsonNode header = decodeJson(parts[0]);
    JsonNode claims = decodeJson(parts[1]);
    if (!"HS256".equals(header.path("alg").asText())) {
      throw new UnauthorizedException("the token is not signed with HS256");
    }
    LiveKitApiKey apiKey = accessTokens.apiKey();
    if (!apiKey.key().equals(claims.path("iss").asText())) {
      throw new UnauthorizedException("the token is issued by an unknown API key");
    }
    if (!MessageDigest.isEqual(
        hmac(apiKey.secret(), parts[0] + "." + parts[1]), decode(parts[2]))) {
      throw new UnauthorizedException("the token signature does not match");
    }
    long now = Instant.now(clock).getEpochSecond();
    if (!claims.path("exp").canConvertToLong()) {
      throw new UnauthorizedException("the token has no expiry");
    }
    if (now > claims.path("exp").asLong() + LEEWAY.toSeconds()) {
      throw new UnauthorizedException("the token is expired");
    }
    if (claims.has("nbf") && now < claims.path("nbf").asLong() - LEEWAY.toSeconds()) {
      throw new UnauthorizedException("the token is not valid yet");
    }
    if (!MessageDigest.isEqual(
        claims.path("sha256").asText("").getBytes(StandardCharsets.UTF_8),
        bodyHash(body).getBytes(StandardCharsets.UTF_8))) {
      throw new UnauthorizedException("the body does not match the token checksum");
    }
  }

  private JsonNode decodeJson(String part) {
    try {
      JsonNode node = objectMapper.readTree(decode(part));
      if (node == null || !node.isObject()) {
        throw new UnauthorizedException("the token is not a JWT");
      }
      return node;
    } catch (IOException e) {
      throw new UnauthorizedException("the token is not a JWT");
    }
  }

  private static byte[] decode(String part) {
    try {
      return Base64.getUrlDecoder().decode(part);
    } catch (IllegalArgumentException e) {
      throw new UnauthorizedException("the token is not base64url");
    }
  }

  private static byte[] hmac(String secret, String signed) {
    try {
      Mac mac = Mac.getInstance(HMAC_SHA256);
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
      return mac.doFinal(signed.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HmacSHA256 is not available", e);
    }
  }

  private static String bodyHash(byte[] body) {
    try {
      return Base64.getEncoder()
          .encodeToString(MessageDigest.getInstance("SHA-256").digest(body));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }
}
