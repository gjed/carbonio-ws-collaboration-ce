// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.it.web.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.Parameter.param;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zextras.carbonio.chats.api.AttachmentsApi;
import com.zextras.carbonio.chats.api.RoomsApi;
import com.zextras.carbonio.chats.core.data.entity.Message;
import com.zextras.carbonio.chats.core.utils.StringFormatUtils;
import com.zextras.carbonio.chats.it.annotations.ApiIntegrationTest;
import com.zextras.carbonio.chats.it.tools.ResteasyRequestDispatcher;
import com.zextras.carbonio.chats.it.tools.StorageMockServer;
import com.zextras.carbonio.chats.it.utils.IntegrationTestUtils;
import com.zextras.carbonio.chats.it.utils.MockedAccount;
import com.zextras.carbonio.chats.it.utils.MockedAccount.MockedAccountType;
import com.zextras.carbonio.chats.model.RoomTypeDto;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.http.entity.ContentType;
import org.jboss.resteasy.mock.MockHttpResponse;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockserver.model.HttpResponse;
import org.mockserver.model.JsonBody;

@ApiIntegrationTest
class MessageTimeLimitIT {

  private static final String ORIGINAL_TEXT = "original";
  private static final String EDIT_EXPIRED = "The time limit to edit message '%s' has expired";
  private static final String DELETE_EXPIRED = "The time limit to delete message '%s' has expired";
  private static final String EDIT_NOT_ALLOWED =
      "Not a room member, not the sender, or message is deleted";
  private static final String DELETE_NOT_ALLOWED =
      "Not a room member, not the sender, or message already deleted";

  private final ResteasyRequestDispatcher dispatcher;
  private final ObjectMapper objectMapper;
  private final IntegrationTestUtils integrationTestUtils;
  private final StorageMockServer storageMockServer;

  private static UUID aUserId;
  private static UUID bUserId;
  private static UUID guestId;
  private static String aToken;
  private static String bToken;
  private static String guestToken;

  private UUID roomId;

  public MessageTimeLimitIT(
      RoomsApi roomsApi,
      AttachmentsApi attachmentsApi,
      ResteasyRequestDispatcher dispatcher,
      ObjectMapper objectMapper,
      IntegrationTestUtils integrationTestUtils,
      StorageMockServer storageMockServer) {
    this.dispatcher = dispatcher;
    this.objectMapper = objectMapper;
    this.integrationTestUtils = integrationTestUtils;
    this.storageMockServer = storageMockServer;
    this.dispatcher.getRegistry().addSingletonResource(roomsApi);
    this.dispatcher.getRegistry().addSingletonResource(attachmentsApi);
  }

  @BeforeAll
  static void initAll() {
    aUserId = MockedAccount.getAccount(MockedAccountType.SNOOPY).getUUID();
    aToken = MockedAccount.getAccount(MockedAccountType.SNOOPY).getToken();
    bUserId = MockedAccount.getAccount(MockedAccountType.CHARLIE_BROWN).getUUID();
    bToken = MockedAccount.getAccount(MockedAccountType.CHARLIE_BROWN).getToken();
    guestId = MockedAccount.getAccount(MockedAccountType.HARLOCK).getUUID();
    guestToken = MockedAccount.getAccount(MockedAccountType.HARLOCK).getToken();
  }

  @BeforeEach
  void setUp() {
    roomId = UUID.randomUUID();
    integrationTestUtils.generateAndSaveRoom(
        roomId, RoomTypeDto.GROUP, "time-limit", List.of(aUserId, bUserId, guestId));
    storageMockServer
        .when(
            request()
                .withMethod("PUT")
                .withPath("/upload")
                .withQueryStringParameter(param("type", "chats")))
        .respond(
            HttpResponse.response()
                .withStatusCode(201)
                .withBody(
                    JsonBody.json(
                        new StorageMockServer.UploadResponse()
                            .digest("")
                            .digestAlgorithm("")
                            .size(3L))));
  }

  private String sendText(String token) throws Exception {
    MockHttpResponse response =
        dispatcher.post(
            String.format("/rooms/%s/messages", roomId),
            objectMapper.writeValueAsString(Map.of("text", ORIGINAL_TEXT)),
            token);
    assertEquals(201, response.getStatus(), response.getContentAsString());
    return objectMapper.readTree(response.getContentAsString()).get("id").asText();
  }

  private String sendBackdated(String token, long minutesAgo) throws Exception {
    String id = sendText(token);
    integrationTestUtils.setMessageTime(id, OffsetDateTime.now().minusMinutes(minutesAgo));
    return id;
  }

  private MockHttpResponse edit(String messageId, String token) throws Exception {
    return dispatcher.put(
        String.format("/rooms/%s/messages/%s/edit", roomId, messageId),
        objectMapper.writeValueAsString(Map.of("text", "changed")),
        token);
  }

  private MockHttpResponse delete(String messageId, String token) throws Exception {
    return dispatcher.delete(String.format("/rooms/%s/messages/%s", roomId, messageId), token);
  }

  private Message stored(String messageId) {
    return integrationTestUtils.getMessageById(messageId).orElseThrow();
  }

  private void assertForbidden(MockHttpResponse response, String expectedText) throws Exception {
    assertEquals(403, response.getStatus(), response.getContentAsString());
    assertTrue(
        response.getContentAsString().contains(expectedText), response.getContentAsString());
  }

  @Test
  @DisplayName("Editing an own message older than the limit is a 403 expired and keeps the text")
  void editOwnExpired() throws Exception {
    String id = sendBackdated(aToken, 11);

    assertForbidden(edit(id, aToken), String.format(EDIT_EXPIRED, id));

    assertEquals(ORIGINAL_TEXT, stored(id).getText());
  }

  @Test
  @DisplayName("Editing an own message younger than the limit succeeds")
  void editOwnWithinLimit() throws Exception {
    String id = sendBackdated(aToken, 9);

    MockHttpResponse response = edit(id, aToken);

    assertEquals(200, response.getStatus(), response.getContentAsString());
    assertEquals("changed", stored(id).getText());
  }

  @Test
  @DisplayName("Deleting an own message older than the limit is a 403 expired and keeps it")
  void deleteOwnExpired() throws Exception {
    String id = sendBackdated(aToken, 11);

    assertForbidden(delete(id, aToken), String.format(DELETE_EXPIRED, id));

    assertFalse(stored(id).isDeleted());
  }

  @Test
  @DisplayName("Deleting an own message younger than the limit succeeds")
  void deleteOwnWithinLimit() throws Exception {
    String id = sendBackdated(aToken, 9);

    MockHttpResponse response = delete(id, aToken);

    assertEquals(204, response.getStatus(), response.getContentAsString());
    assertTrue(stored(id).isDeleted());
  }

  @Test
  @DisplayName("Editing an old message of another user is the not-allowed 403, not expired")
  void editOthersOldMessage() throws Exception {
    String id = sendBackdated(aToken, 11);

    assertForbidden(edit(id, bToken), EDIT_NOT_ALLOWED);

    assertEquals(ORIGINAL_TEXT, stored(id).getText());
  }

  @Test
  @DisplayName("Deleting an old message of another user is the not-allowed 403, not expired")
  void deleteOthersOldMessage() throws Exception {
    String id = sendBackdated(aToken, 11);

    assertForbidden(delete(id, bToken), DELETE_NOT_ALLOWED);

    assertFalse(stored(id).isDeleted());
  }

  @Test
  @DisplayName("Deleting an old own message that is already deleted is the not-allowed 403")
  void deleteAlreadyDeletedOld() throws Exception {
    String id = sendText(aToken);
    assertEquals(204, delete(id, aToken).getStatus());
    integrationTestUtils.setMessageTime(id, OffsetDateTime.now().minusMinutes(11));

    assertForbidden(delete(id, aToken), DELETE_NOT_ALLOWED);
  }

  @Test
  @DisplayName("A guest editing an own message older than 10 minutes is a 403 expired")
  void guestEditExpired() throws Exception {
    String id = sendBackdated(guestToken, 11);

    assertForbidden(edit(id, guestToken), String.format(EDIT_EXPIRED, id));

    assertEquals(ORIGINAL_TEXT, stored(id).getText());
  }

  @Test
  @DisplayName("A guest editing an own message younger than 10 minutes succeeds")
  void guestEditWithinLimit() throws Exception {
    String id = sendBackdated(guestToken, 9);

    assertEquals(200, edit(id, guestToken).getStatus());
    assertEquals("changed", stored(id).getText());
  }

  @Test
  @DisplayName("Gallery delete of an own attachment older than the limit still succeeds")
  void galleryDeleteIgnoresTimeLimit() throws Exception {
    MockHttpResponse upload =
        dispatcher.postMultipart(
            String.format("/rooms/%s/attachments", roomId),
            new byte[] {1, 2, 3},
            Map.of("contentLength", "3"),
            StringFormatUtils.encodeToUtf8("old.png"),
            ContentType.create("image/png"),
            aToken);
    assertEquals(201, upload.getStatus(), upload.getContentAsString());
    JsonNode created = objectMapper.readTree(upload.getContentAsString());
    String messageId = created.get("id").asText();
    String fileId = created.get("attachmentId").asText();
    OffsetDateTime old = OffsetDateTime.now().minusMinutes(11);
    integrationTestUtils.setMessageTime(messageId, old);
    integrationTestUtils.setFileTime(fileId, old);
    storageMockServer.mockDelete(fileId, true);

    MockHttpResponse response = dispatcher.delete("/attachments/" + fileId, aToken);

    assertEquals(204, response.getStatus(), response.getContentAsString());
    assertTrue(integrationTestUtils.getFileMetadataById(UUID.fromString(fileId)).isEmpty());
  }
}
