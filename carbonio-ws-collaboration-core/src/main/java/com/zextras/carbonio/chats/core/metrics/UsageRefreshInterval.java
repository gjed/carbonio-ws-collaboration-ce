// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.metrics;

import java.time.Duration;

@FunctionalInterface
public interface UsageRefreshInterval {

  Duration DEFAULT = Duration.ofHours(1);

  Duration get();
}
