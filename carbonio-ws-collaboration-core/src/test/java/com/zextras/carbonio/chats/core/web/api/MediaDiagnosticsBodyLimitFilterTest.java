// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.web.api;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.chats.core.annotations.UnitTest;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@UnitTest
class MediaDiagnosticsBodyLimitFilterTest {

  private static final String PATH =
      "/meetings/7d0ab8c2-4b0e-4f55-9f0e-6f6b4b2f5a11/media/diagnostics";

  private final MediaDiagnosticsBodyLimitFilter filter = new MediaDiagnosticsBodyLimitFilter();

  private static ContainerRequestContext request(
      String method, String path, byte[] body, int length) {
    ContainerRequestContext request = mock(ContainerRequestContext.class);
    UriInfo uriInfo = mock(UriInfo.class);
    when(uriInfo.getPath()).thenReturn(path);
    when(request.getUriInfo()).thenReturn(uriInfo);
    when(request.getMethod()).thenReturn(method);
    when(request.getLength()).thenReturn(length);
    when(request.getEntityStream()).thenReturn(new ByteArrayInputStream(body));
    return request;
  }

  private static int abortedStatus(ContainerRequestContext request) {
    ArgumentCaptor<Response> response = ArgumentCaptor.forClass(Response.class);
    verify(request).abortWith(response.capture());
    return response.getValue().getStatus();
  }

  @Test
  @DisplayName("A body of 64 KiB is passed on unchanged")
  void bodyAtTheLimit_isPassedOn() throws Exception {
    byte[] body = new byte[MediaDiagnosticsBodyLimitFilter.MAX_BODY_BYTES];
    ContainerRequestContext request = request("POST", PATH, body, body.length);

    filter.filter(request);

    verify(request, never()).abortWith(any());
    ArgumentCaptor<InputStream> stream = ArgumentCaptor.forClass(InputStream.class);
    verify(request).setEntityStream(stream.capture());
    assertArrayEquals(body, stream.getValue().readAllBytes());
  }

  @Test
  @DisplayName("A declared length over 64 KiB is too large before reading anything")
  void declaredLengthOverTheLimit_isTooLarge() throws Exception {
    ContainerRequestContext request =
        request("POST", PATH, new byte[0], MediaDiagnosticsBodyLimitFilter.MAX_BODY_BYTES + 1);

    filter.filter(request);

    assertEquals(413, abortedStatus(request));
    verify(request, never()).getEntityStream();
  }

  @Test
  @DisplayName("A body without a length that goes over 64 KiB is too large")
  void undeclaredBodyOverTheLimit_isTooLarge() throws Exception {
    ContainerRequestContext request =
        request("POST", PATH, new byte[MediaDiagnosticsBodyLimitFilter.MAX_BODY_BYTES + 1], -1);

    filter.filter(request);

    assertEquals(413, abortedStatus(request));
    verify(request, never()).setEntityStream(any());
  }

  @Test
  @DisplayName("Other requests are not touched")
  void otherRequests_areNotTouched() throws Exception {
    byte[] big = new byte[MediaDiagnosticsBodyLimitFilter.MAX_BODY_BYTES + 1];
    ContainerRequestContext otherPath =
        request("POST", "/meetings/7d0ab8c2-4b0e-4f55-9f0e-6f6b4b2f5a11/join", big, big.length);
    ContainerRequestContext otherMethod = request("PUT", PATH, big, big.length);

    filter.filter(otherPath);
    filter.filter(otherMethod);

    verify(otherPath, never()).abortWith(any());
    verify(otherPath, never()).getEntityStream();
    verify(otherMethod, never()).abortWith(any());
    verify(otherMethod, never()).getEntityStream();
  }
}
