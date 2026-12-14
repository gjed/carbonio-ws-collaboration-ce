// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.extensions;

import static org.mockserver.model.HttpRequest.request;

import com.google.inject.Injector;
import com.zextras.carbonio.chats.core.config.ConfigName;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.it.config.InMemoryConfigStore;
import com.zextras.carbonio.chats.it.tools.DrainableDeferredVideoServerCalls;
import com.zextras.carbonio.chats.it.tools.VideoServerMockServer;
import java.util.Optional;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ExtensionContext.Namespace;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolutionException;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.mockserver.model.ClearType;

public class VideoServerExtension
    implements AfterEachCallback, BeforeAllCallback, ParameterResolver {

  public static final String API_KEY = "fake-livekit-api-key";
  public static final String API_SECRET = "fake-livekit-api-secret-fixture-0123456789";

  private static final String SERVER_HOST = "localhost";
  private static final Namespace EXTENSION_NAMESPACE = Namespace.create(VideoServerExtension.class);
  private static final String CLIENT_STORE_ENTRY = "video_server__client";

  @Override
  public void beforeAll(ExtensionContext context) {
    context
        .getRoot()
        .getStore(EXTENSION_NAMESPACE)
        .getOrComputeIfAbsent(
            CLIENT_STORE_ENTRY,
            (key) -> {
              ChatsLogger.debug("Starting Video Server mock...");
              VideoServerMockServer client = new VideoServerMockServer(0);
              InMemoryConfigStore.set(ConfigName.VIDEO_SERVER_HOST, SERVER_HOST);
              InMemoryConfigStore.set(
                  ConfigName.VIDEO_SERVER_PORT, Integer.toString(client.getLocalPort()));
              InMemoryConfigStore.set(ConfigName.VIDEO_SERVER_API_KEY, API_KEY);
              InMemoryConfigStore.set(ConfigName.VIDEO_SERVER_API_SECRET, API_SECRET);
              return client;
            },
            VideoServerMockServer.class);
  }

  @Override
  public boolean supportsParameter(
      ParameterContext parameterContext, ExtensionContext extensionContext)
      throws ParameterResolutionException {
    return parameterContext.getParameter().getType().equals(VideoServerMockServer.class);
  }

  @Override
  public Object resolveParameter(
      ParameterContext parameterContext, ExtensionContext extensionContext)
      throws ParameterResolutionException {
    if (parameterContext.getParameter().getType().equals(VideoServerMockServer.class)) {
      return Optional.ofNullable(
              extensionContext.getRoot().getStore(EXTENSION_NAMESPACE).get(CLIENT_STORE_ENTRY))
          .orElseThrow(
              () -> new ParameterResolutionException(parameterContext.getParameter().getName()));
    } else {
      throw new ParameterResolutionException(parameterContext.getParameter().getName());
    }
  }

  @Override
  public void afterEach(ExtensionContext context) {
    Optional.ofNullable(
            context
                .getRoot()
                .getStore(Namespace.GLOBAL)
                .get(GuiceExtension.GUICE_STORE_ENTRY, Injector.class))
        .ifPresent(
            injector -> injector.getInstance(DrainableDeferredVideoServerCalls.class).awaitIdle());
    Optional.ofNullable(context.getRoot().getStore(EXTENSION_NAMESPACE).get(CLIENT_STORE_ENTRY))
        .map(mock -> (VideoServerMockServer) mock)
        .ifPresent(
            mock -> {
              mock.clear(request(), ClearType.LOG);
              mock.resetRoomService();
              mock.setIsAliveResponse(true);
            });
  }
}
