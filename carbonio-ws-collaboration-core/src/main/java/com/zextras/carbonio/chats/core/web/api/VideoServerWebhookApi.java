// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.web.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.exception.UnauthorizedException;
import com.zextras.carbonio.chats.core.exception.VideoServerException;
import com.zextras.carbonio.chats.core.infrastructure.videoserver.impl.LiveKitWebhookVerifier;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.service.impl.VideoServerPresence;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import java.io.IOException;
import java.io.InputStream;

/** Receives the webhooks livekit-server posts through the videoserver sidecar. */
@Singleton
@Path(VideoServerWebhookApi.PATH)
public class VideoServerWebhookApi {

  public static final String PATH = "/videoserver/webhooks";
  static final int MAX_BODY_BYTES = 1 << 20;

  private final LiveKitWebhookVerifier verifier;
  private final VideoServerPresence presence;
  private final ObjectMapper objectMapper;

  @Inject
  public VideoServerWebhookApi(
      LiveKitWebhookVerifier verifier, VideoServerPresence presence, ObjectMapper objectMapper) {
    this.verifier = verifier;
    this.presence = presence;
    this.objectMapper = objectMapper;
  }

  @POST
  @Consumes(MediaType.WILDCARD)
  public Response receive(
      @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization, InputStream body)
      throws IOException {
    byte[] bytes = body.readNBytes(MAX_BODY_BYTES + 1);
    if (bytes.length > MAX_BODY_BYTES) {
      return Response.status(Status.REQUEST_ENTITY_TOO_LARGE).build();
    }
    try {
      verifier.verify(authorization, bytes);
    } catch (UnauthorizedException e) {
      ChatsLogger.warn("Videoserver webhook rejected: " + e.getDebugInfo());
      return Response.status(Status.UNAUTHORIZED).build();
    } catch (VideoServerException e) {
      ChatsLogger.warn("Videoserver webhook not verified: " + e.getDebugInfo());
      return Response.status(Status.SERVICE_UNAVAILABLE).build();
    }
    JsonNode event;
    try {
      event = objectMapper.readTree(bytes);
    } catch (IOException e) {
      return Response.status(Status.BAD_REQUEST).build();
    }
    if (event == null || !event.isObject()) {
      return Response.status(Status.BAD_REQUEST).build();
    }
    return presence.onWebhook(event)
        ? Response.ok().build()
        : Response.status(Status.SERVICE_UNAVAILABLE).build();
  }
}
