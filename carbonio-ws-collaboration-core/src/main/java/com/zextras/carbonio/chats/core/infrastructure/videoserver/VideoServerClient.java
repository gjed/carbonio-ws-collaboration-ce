// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.videoserver;

import jakarta.annotation.Nullable;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

// failures throw VideoServerUnreachableException (node not reached) or VideoServerException
public interface VideoServerClient {

  void createRoom(String room);

  /** Returns false when the room does not exist. */
  boolean deleteRoom(String room);

  /** Returns false when the room does not exist. */
  boolean updateRoomMetadata(String room, String metadata);

  /**
   * Tokens of the identity issued before {@code revokeTokensIssuedBefore} are revoked when the
   * videoserver has token revocation enabled; null leaves the cutoff to the videoserver.
   */
  void removeParticipant(String room, String identity, @Nullable Instant revokeTokensIssuedBefore);

  Optional<VideoServerParticipant> getParticipant(String room, String identity);

  void mutePublishedTrack(String room, String identity, String trackSid);

  /** Attributes only, never permissions: a permission update revokes the participant's tokens. */
  void updateParticipantAttributes(String room, String identity, Map<String, String> attributes);

  void sendData(String room, List<String> destinationIdentities, String topic, byte[] data);

  boolean isHealthy();
}
