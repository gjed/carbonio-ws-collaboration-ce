-- SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
--
-- SPDX-License-Identifier: AGPL-3.0-only

-- Serves the count of distinct senders over a recent time window without scanning the whole table.
CREATE INDEX IF NOT EXISTS MESSAGE_CREATED_AT_SENDER_IDX ON CHATS.MESSAGE (CREATED_AT) INCLUDE (SENDER_ID);
