// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.utils;

import java.nio.charset.StandardCharsets;

// Pure ASCII on purpose: Jetty writes every header char above U+00FF as a space.
public final class ContentDispositionUtils {

  private static final char[] HEX = "0123456789ABCDEF".toCharArray();

  private static final String ATTR_CHAR_SYMBOLS = "!#$&+-.^_`|~";

  private ContentDispositionUtils() {}

  public static String inline(String fileName) {
    return "inline; filename=\""
        + asciiFallback(fileName)
        + "\"; filename*=UTF-8''"
        + encodeRfc8187(fileName);
  }

  static String asciiFallback(String fileName) {
    StringBuilder fallback = new StringBuilder(fileName.length());
    fileName
        .codePoints()
        .forEach(
            c -> fallback.append(c >= 0x20 && c < 0x7F && c != '"' && c != '\\' ? (char) c : '_'));
    return fallback.toString();
  }

  static String encodeRfc8187(String fileName) {
    byte[] bytes = fileName.getBytes(StandardCharsets.UTF_8);
    StringBuilder encoded = new StringBuilder(bytes.length * 3);
    for (byte b : bytes) {
      int c = b & 0xFF;
      if ((c >= 'A' && c <= 'Z')
          || (c >= 'a' && c <= 'z')
          || (c >= '0' && c <= '9')
          || ATTR_CHAR_SYMBOLS.indexOf(c) >= 0) {
        encoded.append((char) c);
      } else {
        encoded.append('%').append(HEX[c >> 4]).append(HEX[c & 0x0F]);
      }
    }
    return encoded.toString();
  }
}
