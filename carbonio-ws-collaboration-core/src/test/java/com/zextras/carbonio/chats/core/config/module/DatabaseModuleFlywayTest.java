// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.config.module;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.zaxxer.hikari.HikariDataSource;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.config.MessageDispatcherCredentials;
import java.lang.reflect.Method;
import org.flywaydb.core.Flyway;
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@UnitTest
class DatabaseModuleFlywayTest {

  private static Flyway flyway() throws Exception {
    Method provider =
        DatabaseModule.class.getDeclaredMethod(
            "getFlyway", HikariDataSource.class, MessageDispatcherCredentials.class);
    provider.setAccessible(true);
    try (HikariDataSource dataSource = new HikariDataSource()) {
      return (Flyway)
          provider.invoke(
              new DatabaseModule(),
              dataSource,
              new MessageDispatcherCredentials("127.0.0.1", 1, null, null, null));
    }
  }

  @Test
  @DisplayName(
      "Each migration commits on its own: a failed start resumes from the failed migration")
  void migrationsAreNotGrouped() throws Exception {
    assertFalse(flyway().getConfiguration().isGroup());
  }

  @Test
  @DisplayName("The lock is a session lock on the migration connection")
  void lockIsHeldByTheMigrationConnection() throws Exception {
    assertFalse(
        flyway()
            .getConfigurationExtension(PostgreSQLConfigurationExtension.class)
            .isTransactionalLock());
  }
}
