// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver.impl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.exception.UnauthorizedException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.VideoServerConfig;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

@UnitTest
class LiveKitWebhookVerifierTest {

  private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");
  private static final String KEY = "fixture-key";
  private static final String SECRET = "fixture-secret-of-at-least-32-chars";
  private static final byte[] BODY =
      "{\"event\":\"participant_left\",\"room\":{\"name\":\"r\"}}".getBytes(StandardCharsets.UTF_8);

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final LiveKitWebhookVerifier verifier;

  LiveKitWebhookVerifierTest() {
    VideoServerConfig config = mock(VideoServerConfig.class);
    when(config.getApiKey()).thenReturn(Optional.of(KEY));
    when(config.getApiSecret()).thenReturn(Optional.of(SECRET));
    Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    verifier =
        new LiveKitWebhookVerifier(
            new LiveKitAccessTokens(config, objectMapper, clock), objectMapper, clock);
  }

  @Test
  void tokenSignedWithTheSharedSecretOverThisBody_isAccepted() throws Exception {
    assertDoesNotThrow(() -> verifier.verify(token(KEY, SECRET, sha256(BODY), NOW), BODY));
  }

  @Test
  void tokenWithinTheLeewayAfterItsExpiry_isAccepted() throws Exception {
    String token = token(KEY, SECRET, sha256(BODY), NOW.minusSeconds(5 * 60 + 59));

    assertDoesNotThrow(() -> verifier.verify(token, BODY));
  }

  @Test
  void missingHeader_isRejected() {
    assertRejected("no Authorization header", null);
    assertRejected("no Authorization header", " ");
  }

  @Test
  void badSignature_isRejected() throws Exception {
    assertRejected(
        "the token signature does not match", token(KEY, "another-secret", sha256(BODY), NOW));
  }

  @Test
  void bodyThatIsNotTheSignedOne_isRejected() throws Exception {
    String token = token(KEY, SECRET, sha256(BODY), NOW);

    UnauthorizedException error =
        assertThrows(
            UnauthorizedException.class,
            () -> verifier.verify(token, "{\"event\":\"room_finished\"}".getBytes()));
    assertEquals("the body does not match the token checksum", error.getDebugInfo());
  }

  @Test
  void tokenWithoutChecksum_isRejected() throws Exception {
    assertRejected("the body does not match the token checksum", token(KEY, SECRET, null, NOW));
  }

  @Test
  void tokenOfAnotherApiKey_isRejected() throws Exception {
    assertRejected(
        "the token is issued by an unknown API key", token("other-key", SECRET, sha256(BODY), NOW));
  }

  @Test
  void expiredToken_isRejected() throws Exception {
    assertRejected(
        "the token is expired", token(KEY, SECRET, sha256(BODY), NOW.minusSeconds(6 * 60 + 1)));
  }

  @Test
  void tokenNotValidYet_isRejected() throws Exception {
    assertRejected(
        "the token is not valid yet", token(KEY, SECRET, sha256(BODY), NOW.plusSeconds(61)));
  }

  @Test
  void unsignedToken_isRejected() throws Exception {
    String[] parts = token(KEY, SECRET, sha256(BODY), NOW).split("\\.");
    String header =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));

    assertRejected("the token is not signed with HS256", header + "." + parts[1] + ".");
  }

  @Test
  void bearerPrefixOrGarbage_isRejected() throws Exception {
    assertRejected(
        "the token is not base64url", "Bearer " + token(KEY, SECRET, sha256(BODY), NOW));
    assertRejected("the Authorization header is not a JWT", "not-a-token");
  }

  private void assertRejected(String reason, String authorization) {
    UnauthorizedException error =
        assertThrows(UnauthorizedException.class, () -> verifier.verify(authorization, BODY));
    assertEquals(reason, error.getDebugInfo());
  }

  static String sha256(byte[] body) throws Exception {
    return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(body));
  }

  /** The token livekit-server's webhook notifier sends: valid for 5 minutes from issuedAt. */
  static String token(String key, String secret, String sha256, Instant issuedAt)
      throws Exception {
    ObjectMapper objectMapper = new ObjectMapper();
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", key);
    claims.put("nbf", issuedAt.getEpochSecond());
    claims.put("exp", issuedAt.getEpochSecond() + 300);
    claims.put("video", Map.of());
    if (sha256 != null) {
      claims.put("sha256", sha256);
    }
    Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
    String unsigned =
        encoder.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes())
            + "."
            + encoder.encodeToString(objectMapper.writeValueAsBytes(claims));
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return unsigned + "." + encoder.encodeToString(mac.doFinal(unsigned.getBytes()));
  }
}
