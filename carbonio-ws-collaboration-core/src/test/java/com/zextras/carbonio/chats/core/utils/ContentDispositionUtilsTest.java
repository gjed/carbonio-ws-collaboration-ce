// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zextras.carbonio.chats.core.annotations.UnitTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@UnitTest
class ContentDispositionUtilsTest {

  @Test
  @DisplayName("An ASCII name is kept in both parameters")
  void asciiName() {
    assertEquals(
        "inline; filename=\"snoopy.jpg\"; filename*=UTF-8''snoopy.jpg",
        ContentDispositionUtils.inline("snoopy.jpg"));
  }

  @Test
  @DisplayName("A Devanagari name is percent-encoded as UTF-8 and replaced in the fallback")
  void devanagariName() {
    assertEquals(
        "inline; filename=\"__ _- __.docx\"; filename*=UTF-8''"
            + "%E0%A4%AB%E0%A4%BE%20%E0%A5%AD-%20%E0%A4%AC%E0%A5%88.docx",
        ContentDispositionUtils.inline("फा ७- बै.docx"));
  }

  @Test
  @DisplayName("Latin-1 letters are percent-encoded too, not sent as raw ISO-8859-1 bytes")
  void latin1Name() {
    assertEquals(
        "inline; filename=\"foto __.jpg\"; filename*=UTF-8''foto%20%C3%A0%C3%A8.jpg",
        ContentDispositionUtils.inline("foto àè.jpg"));
  }

  @Test
  @DisplayName("A supplementary character is one placeholder in the fallback")
  void supplementaryCharacter() {
    assertEquals("_ a.png", ContentDispositionUtils.asciiFallback("😀 a.png"));
    assertEquals("%F0%9F%98%80%20a.png", ContentDispositionUtils.encodeRfc8187("😀 a.png"));
  }

  @Test
  @DisplayName("Quotes, backslashes and control characters cannot break the header")
  void unsafeCharacters() {
    String value = ContentDispositionUtils.inline("a\"b\\c\r\nd;e*f'g%h.txt");
    assertEquals(
        "inline; filename=\"a_b_c__d;e*f'g%h.txt\"; filename*=UTF-8''"
            + "a%22b%5Cc%0D%0Ad%3Be%2Af%27g%25h.txt",
        value);
  }

  @Test
  @DisplayName("Space is %20 and the RFC 8187 attr-char symbols stay literal")
  void attrChars() {
    assertEquals("a%20b!#$&+-.^_`|~", ContentDispositionUtils.encodeRfc8187("a b!#$&+-.^_`|~"));
  }

  @Test
  @DisplayName("The value is always printable ASCII")
  void alwaysAscii() {
    String value =
        ContentDispositionUtils.inline("फाराम न ७२ नगद धरौट जम्मा गरेको.docx\u0000\u00ff😀");
    assertTrue(value.chars().allMatch(c -> c >= 0x20 && c < 0x7F), value);
  }
}
