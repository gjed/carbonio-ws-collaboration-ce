// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.data.entity.FileMetadata;
import com.zextras.carbonio.chats.core.service.RoomAccess;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import java.util.UUID;

@Singleton
public class AttachmentAccessValidator {

  private final RoomAccess roomAccess;

  @Inject
  public AttachmentAccessValidator(RoomAccess roomAccess) {
    this.roomAccess = roomAccess;
  }

  public void validate(FileMetadata metadata, UserPrincipal user) {
    roomAccess.requireMember(UUID.fromString(metadata.getRoomId()), user);
  }
}
