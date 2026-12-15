// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.data.type;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.carbonio.chats.core.annotations.UnitTest;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

@UnitTest
class CarbonioAttributeTest {

  private static final Duration FALLBACK = Duration.ofSeconds(42);

  private static Duration parse(String raw) {
    return CarbonioAttribute.WSC_MESSAGE_EDIT_TIME_LIMIT.asDuration(
        Map.of(CarbonioAttribute.WSC_MESSAGE_EDIT_TIME_LIMIT.getValue(), raw), FALLBACK);
  }

  static Stream<Arguments> ldapDurations() {
    return Stream.of(
        Arguments.of("10m", Duration.ofMinutes(10)),
        Arguments.of(" 10m ", Duration.ofMinutes(10)),
        Arguments.of("0m", Duration.ZERO),
        Arguments.of("2h", Duration.ofHours(2)),
        Arguments.of("30s", Duration.ofSeconds(30)),
        Arguments.of("1d", Duration.ofDays(1)),
        Arguments.of("500ms", Duration.ofMillis(500)),
        Arguments.of("45", Duration.ofSeconds(45)));
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @MethodSource("ldapDurations")
  @DisplayName("asDuration reads the LDAP duration format; a bare number is seconds")
  void asDuration_ldapFormat(String raw, Duration expected) {
    assertEquals(expected, parse(raw));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "  ", "m", "10x", "-5m", "1.5h", "10 m", "99999999999999999999d"})
  @DisplayName("asDuration falls back to the default on a value it cannot read")
  void asDuration_invalid_default(String raw) {
    assertEquals(FALLBACK, parse(raw));
  }

  @Test
  @DisplayName("asDuration falls back to the default when the attribute is missing")
  void asDuration_missing_default() {
    assertEquals(
        FALLBACK, CarbonioAttribute.WSC_MESSAGE_EDIT_TIME_LIMIT.asDuration(Map.of(), FALLBACK));
  }
}
