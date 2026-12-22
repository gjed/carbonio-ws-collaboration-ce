// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.web.exceptions;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.metrics.ChatsMetrics;
import com.zextras.carbonio.chats.core.metrics.ResourcePathTemplates;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Request;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.ext.Provider;
import java.lang.reflect.Method;

@Singleton
@Provider
public class DefaultExceptionHandler extends ExceptionHandler<Exception> {

  private final ChatsMetrics chatsMetrics;

  @Context private ResourceInfo resourceInfo;

  @Context private Request request;

  @Inject
  public DefaultExceptionHandler(ChatsMetrics chatsMetrics) {
    this.chatsMetrics = chatsMetrics;
  }

  @Override
  public Response toResponse(Exception exception) {
    chatsMetrics.unexpectedException(call(), exception);
    return handleException(
        exception,
        exception.getMessage(),
        Status.INTERNAL_SERVER_ERROR.getStatusCode(),
        Status.INTERNAL_SERVER_ERROR.getReasonPhrase(),
        true);
  }

  private String call() {
    Method method = resourceInfo == null ? null : resourceInfo.getResourceMethod();
    if (method == null) {
      return ResourcePathTemplates.UNKNOWN;
    }
    return ResourcePathTemplates.method(request == null ? null : request.getMethod())
        + " "
        + ResourcePathTemplates.template(resourceInfo.getResourceClass(), method);
  }
}
