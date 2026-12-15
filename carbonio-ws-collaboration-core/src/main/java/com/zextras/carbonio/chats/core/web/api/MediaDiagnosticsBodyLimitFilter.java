// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.web.api;

import com.google.inject.Singleton;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.ext.Provider;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.regex.Pattern;

@Provider
@Singleton
public class MediaDiagnosticsBodyLimitFilter implements ContainerRequestFilter {

  public static final int MAX_BODY_BYTES = 64 * 1024;
  private static final Pattern PATH = Pattern.compile("^/?meetings/[^/]+/media/diagnostics/?$");

  @Override
  public void filter(ContainerRequestContext request) throws IOException {
    if (!HttpMethod.POST.equals(request.getMethod())
        || !PATH.matcher(request.getUriInfo().getPath()).matches()) {
      return;
    }
    if (request.getLength() > MAX_BODY_BYTES) {
      request.abortWith(Response.status(Status.REQUEST_ENTITY_TOO_LARGE).build());
      return;
    }
    byte[] body = request.getEntityStream().readNBytes(MAX_BODY_BYTES + 1);
    if (body.length > MAX_BODY_BYTES) {
      request.abortWith(Response.status(Status.REQUEST_ENTITY_TOO_LARGE).build());
      return;
    }
    request.setEntityStream(new ByteArrayInputStream(body));
  }
}
