// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver;

import java.util.List;
import java.util.Map;

public record VideoServerParticipant(
    String identity, String sid, String state, List<Track> tracks, Map<String, String> attributes) {

  public static final String MICROPHONE = "MICROPHONE";
  public static final String DISCONNECTED = "DISCONNECTED";

  public boolean isConnected() {
    return !DISCONNECTED.equals(state);
  }

  public List<Track> unmutedMicrophones() {
    return tracks.stream()
        .filter(track -> MICROPHONE.equals(track.source()) && !track.muted())
        .toList();
  }

  public record Track(String sid, String source, boolean muted) {}
}
