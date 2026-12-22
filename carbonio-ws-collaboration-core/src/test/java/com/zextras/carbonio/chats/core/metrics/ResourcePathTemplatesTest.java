// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zextras.carbonio.chats.core.annotations.UnitTest;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

@UnitTest
class ResourcePathTemplatesTest {

  @Path("/rooms/")
  interface Api {
    @GET
    @Path("/{roomId}/files/{ name : [a-z]+ }/")
    void files();

    @GET
    void list();
  }

  static class Impl implements Api {
    @Override
    public void files() {}

    @Override
    public void list() {}
  }

  private static String template(String method) throws NoSuchMethodException {
    Method resourceMethod = Impl.class.getMethod(method);
    return ResourcePathTemplates.template(Impl.class, resourceMethod);
  }

  @Test
  void joinsClassAndMethodPathsFromTheInterfaceAndDropsRegexes() throws Exception {
    assertEquals("/rooms/{roomId}/files/{name}", template("files"));
  }

  @Test
  void methodWithoutPathUsesTheClassPath() throws Exception {
    assertEquals("/rooms", template("list"));
  }
}
