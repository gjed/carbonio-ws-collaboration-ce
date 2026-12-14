// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.config.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;

import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.config.MessageDispatcherCredentials;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.migration.JavaMigration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@UnitTest
class DatabaseModuleTest {

  private static final Pattern SQL_MIGRATION = Pattern.compile("V(\\d+(?:_\\d+)*)__.+\\.sql");

  private static List<MigrationVersion> flywayVersions(
      String migrationsLocation, List<JavaMigration> java) throws Exception {
    Path directory =
        Path.of(
            DatabaseModuleTest.class
                .getClassLoader()
                .getResource(migrationsLocation.replaceFirst("^classpath:", ""))
                .toURI());
    List<MigrationVersion> versions = new ArrayList<>();
    try (Stream<Path> files = Files.list(directory)) {
      files
          .map(file -> SQL_MIGRATION.matcher(file.getFileName().toString()))
          .filter(Matcher::matches)
          .forEach(
              sql -> versions.add(MigrationVersion.fromVersion(sql.group(1).replace('_', '.'))));
    }
    java.forEach(migration -> versions.add(migration.getVersion()));
    return versions;
  }

  @Test
  @DisplayName(
      "The SQL and Java Flyway migrations never share a version, or Flyway refuses to start")
  void sqlAndJavaMigrations_neverShareAVersion() throws Exception {
    DatabaseModule module = new DatabaseModule();

    List<MigrationVersion> versions =
        flywayVersions(
            module.migrationsLocation(),
            module.javaMigrations(mock(MessageDispatcherCredentials.class)));

    assertFalse(versions.isEmpty());
    assertEquals(versions.size(), new HashSet<>(versions).size(), versions::toString);
  }
}
