// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service;

import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.MediaDiagnosticsDto;
import java.util.UUID;

public interface MediaDiagnosticsService {

  void log(UUID meetingId, MediaDiagnosticsDto diagnostics, UserPrincipal currentUser);
}
