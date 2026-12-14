// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.tools;

import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;

import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import java.util.List;
import org.junit.jupiter.api.extension.ExtensionContext.Store.CloseableResource;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.matchers.MatchType;
import org.mockserver.model.ClearType;
import org.mockserver.model.Header;
import org.mockserver.model.HttpRequest;
import org.mockserver.model.JsonBody;

public class VideoServerMockServer extends ClientAndServer implements CloseableResource {

  public static final String ROOM_SERVICE_PATH = "/twirp/livekit.RoomService/";
  public static final String CREATE_ROOM = "CreateRoom";
  public static final String DELETE_ROOM = "DeleteRoom";
  public static final String REMOVE_PARTICIPANT = "RemoveParticipant";
  public static final String GET_PARTICIPANT = "GetParticipant";
  public static final String MUTE_PUBLISHED_TRACK = "MutePublishedTrack";
  public static final String UPDATE_ROOM_METADATA = "UpdateRoomMetadata";
  public static final String UPDATE_PARTICIPANT = "UpdateParticipant";
  public static final String SEND_DATA = "SendData";

  private static final List<String> ROOM_SERVICE_METHODS =
      List.of(
          CREATE_ROOM,
          DELETE_ROOM,
          REMOVE_PARTICIPANT,
          GET_PARTICIPANT,
          MUTE_PUBLISHED_TRACK,
          UPDATE_ROOM_METADATA,
          UPDATE_PARTICIPANT,
          SEND_DATA);
  private static final String NOT_FOUND_BODY = "{\"code\":\"not_found\",\"msg\":\"not found\"}";

  public VideoServerMockServer(Integer... ports) {
    super(ports);
    resetRoomService();
    setIsAliveResponse(true);
  }

  public VideoServerMockServer(String remoteHost, Integer remotePort, Integer... ports) {
    super(remoteHost, remotePort, ports);
    resetRoomService();
    setIsAliveResponse(true);
  }

  public void resetRoomService() {
    ROOM_SERVICE_METHODS.forEach(
        method -> {
          if (GET_PARTICIPANT.equals(method)) {
            mockRoomService(method, 404, NOT_FOUND_BODY);
          } else {
            mockRoomService(method, 200, "{}");
          }
        });
  }

  public void mockRoomService(String method, int status, String responseBody) {
    HttpRequest request = roomServiceRequest(method);
    clear(request, ClearType.EXPECTATIONS);
    when(request)
        .respond(
            response()
                .withStatusCode(status)
                .withHeader(Header.header("content-type", "application/json"))
                .withBody(responseBody));
  }

  public void mockRoomServiceError(String method, int status, String code) {
    mockRoomService(
        method, status, String.format("{\"code\":\"%s\",\"msg\":\"mocked %s\"}", code, code));
  }

  public void mockParticipantMicrophone(String identity, String trackSid, boolean muted) {
    mockRoomService(
        GET_PARTICIPANT,
        200,
        String.format(
            "{\"identity\":\"%s\",\"tracks\":[{\"sid\":\"%s\",\"type\":\"AUDIO\","
                + "\"source\":\"MICROPHONE\",\"muted\":%s}]}",
            identity, trackSid, muted));
  }

  public void mockConnectedParticipant(String identity, String attributesJson) {
    mockRoomService(
        GET_PARTICIPANT,
        200,
        String.format(
            "{\"identity\":\"%s\",\"tracks\":[],\"attributes\":%s}", identity, attributesJson));
  }

  public HttpRequest roomServiceRequest(String method) {
    return request()
        .withMethod("POST")
        .withPath(ROOM_SERVICE_PATH + method)
        .withHeader(Header.header("content-type", "application/json"));
  }

  public HttpRequest roomServiceRequest(String method, String partialJsonBody) {
    return roomServiceRequest(method)
        .withBody(JsonBody.json(partialJsonBody, MatchType.ONLY_MATCHING_FIELDS));
  }

  public HttpRequest[] retrieveRoomServiceRequests(String method) {
    return retrieveRecordedRequests(roomServiceRequest(method));
  }

  public HttpRequest getIsAliveRequest() {
    return request().withMethod("GET").withPath("/");
  }

  public void setIsAliveResponse(boolean success) {
    HttpRequest request = getIsAliveRequest();
    clear(request, ClearType.EXPECTATIONS);
    when(request)
        .respond(response().withStatusCode(success ? 200 : 500).withBody(success ? "OK" : "error"));
  }

  @Override
  public void close() {
    ChatsLogger.debug("Stopping Video Server mock...");
    super.close();
  }
}
