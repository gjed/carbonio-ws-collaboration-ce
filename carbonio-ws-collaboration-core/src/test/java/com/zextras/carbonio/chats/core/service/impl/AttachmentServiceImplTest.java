// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.zextras.carbonio.chats.api.RFC3339DateFormat;
import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.config.JacksonConfig;
import com.zextras.carbonio.chats.core.data.entity.FileMetadata;
import com.zextras.carbonio.chats.core.data.entity.FileMetadataBuilder;
import com.zextras.carbonio.chats.core.data.entity.Message;
import com.zextras.carbonio.chats.core.data.entity.Room;
import com.zextras.carbonio.chats.core.data.entity.Subscription;
import com.zextras.carbonio.chats.core.data.model.AttachmentFilter;
import com.zextras.carbonio.chats.core.data.model.AttachmentsPage;
import com.zextras.carbonio.chats.core.data.model.BulkDeleteResult;
import com.zextras.carbonio.chats.core.data.model.FileContentAndMetadata;
import com.zextras.carbonio.chats.core.data.model.PaginationFilter;
import com.zextras.carbonio.chats.core.data.type.FileMetadataType;
import com.zextras.carbonio.chats.core.data.type.RoomType;
import com.zextras.carbonio.chats.core.exception.BadRequestException;
import com.zextras.carbonio.chats.core.exception.ForbiddenException;
import com.zextras.carbonio.chats.core.exception.NotFoundException;
import com.zextras.carbonio.chats.core.exception.StorageException;
import com.zextras.carbonio.chats.core.infrastructure.event.mapper.TimelineItemMapper;
import com.zextras.carbonio.chats.core.infrastructure.messaging.MessageReceivedBroadcaster;
import com.zextras.carbonio.chats.core.infrastructure.storage.StoragesService;
import com.zextras.carbonio.chats.core.infrastructure.websocket.EventWebSocketSessions;
import com.zextras.carbonio.chats.core.metrics.ChatsMetrics;
import com.zextras.carbonio.chats.core.repository.FileMetadataRepository;
import com.zextras.carbonio.chats.core.repository.MessageRepository;
import com.zextras.carbonio.chats.core.repository.MessageWriteRepository;
import com.zextras.carbonio.chats.core.service.AttachmentService;
import com.zextras.carbonio.chats.core.service.RoomAccess;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.TimelineMessageDto;
import com.zextras.carbonio.preview.sdk.PreviewClient;
import com.zextras.carbonio.preview.sdk.Query;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.ws.rs.WebApplicationException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

@UnitTest
public class AttachmentServiceImplTest {

  private static final String MESSAGE_ID = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
  private static final String REPLY_ID = "cccccccc-cccc-cccc-cccc-cccccccccccc";

  private final AttachmentService attachmentService;
  private final FileMetadataRepository fileMetadataRepository;
  private final StoragesService storagesService;
  private final RoomAccess roomAccess;
  private final MessageWriteRepository messageWriteRepository;
  private final MessageRepository messageRepository;
  private final MessageReceivedBroadcaster broadcaster;
  private final ObjectMapper objectMapper;
  private final PreviewClient previewClient;

  public AttachmentServiceImplTest() {
    this.fileMetadataRepository = mock(FileMetadataRepository.class);
    this.storagesService = mock(StoragesService.class);
    this.roomAccess = mock(RoomAccess.class);
    this.messageWriteRepository = mock(MessageWriteRepository.class);
    this.messageRepository = mock(MessageRepository.class);
    this.broadcaster = mock(MessageReceivedBroadcaster.class);
    this.previewClient = mock(PreviewClient.class);
    this.objectMapper =
        JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .build()
            .setDateFormat(new RFC3339DateFormat());
    this.attachmentService =
        new AttachmentServiceImpl(
            this.fileMetadataRepository,
            this.storagesService,
            this.roomAccess,
            this.messageWriteRepository,
            this.messageRepository,
            this.broadcaster,
            new TimelineItemMapper(new JacksonConfig().get()),
            this.objectMapper,
            this.previewClient,
            new AttachmentAccessValidator(roomAccess),
            chatsMetrics);
  }

  private double downloads() {
    return meterRegistry.get("carbonio.wsc.attachments.downloaded").counter().count();
  }

  private static UUID user1Id;
  private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
  private final ChatsMetrics chatsMetrics =
      new ChatsMetrics(meterRegistry, mock(EventWebSocketSessions.class));
  private static UUID user2Id;
  private static UUID user3Id;
  private static UUID roomId;
  private static Room room1;
  private static Room room2;

  @BeforeAll
  public static void initAll() {
    user1Id = UUID.randomUUID();
    user2Id = UUID.randomUUID();
    user3Id = UUID.randomUUID();
    roomId = UUID.randomUUID();
    room1 = Room.create();
    room1
        .id(roomId.toString())
        .type(RoomType.GROUP)
        .name("room1")
        .description("Room one")
        .subscriptions(
            List.of(
                Subscription.create(room1, user1Id.toString()).owner(true),
                Subscription.create(room1, user2Id.toString()).owner(false),
                Subscription.create(room1, user3Id.toString()).owner(false)));
    room2 = Room.create();
    room2
        .id(roomId.toString())
        .type(RoomType.GROUP)
        .name("room2")
        .description("Room two")
        .subscriptions(
            List.of(
                Subscription.create(room1, user1Id.toString()).owner(true),
                Subscription.create(room1, user2Id.toString()).owner(false),
                Subscription.create(room1, user3Id.toString()).owner(false)));
  }

  @Nested
  @DisplayName("Get attachment info by room id tests")
  class GetAttachmentInfoTests {

    @Test
    @DisplayName("Returns a single page of attachments info of the required room")
    void getAttachmentInfoByRoomId_testOkSinglePage() {
      UUID file1Id = UUID.randomUUID();
      UUID file2Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      OffsetDateTime attachmentTimestamp = OffsetDateTime.now();
      when(fileMetadataRepository.getByRoomIdAndType(
              roomId.toString(), FileMetadataType.ATTACHMENT, 11, null, null))
          .thenReturn(
              List.of(
                  FileMetadataBuilder.create()
                      .id(file1Id.toString())
                      .name("image1.jpg")
                      .originalSize(0L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(attachmentTimestamp)
                      .updatedAt(attachmentTimestamp)
                      .build(),
                  FileMetadataBuilder.create()
                      .id(file2Id.toString())
                      .name("pdf1.pdf")
                      .originalSize(0L)
                      .mimeType("application/pdf")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user2Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(attachmentTimestamp.plusHours(1))
                      .updatedAt(attachmentTimestamp.plusHours(1))
                      .build()));
      AttachmentsPage attachmentsPagination =
          attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, null, currentUser);

      assertEquals(2, attachmentsPagination.attachments().size());
      assertEquals(file1Id.toString(), attachmentsPagination.attachments().get(0).getId());
      assertEquals(file2Id.toString(), attachmentsPagination.attachments().get(1).getId());
      assertNull(attachmentsPagination.cursor());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verifyNoMoreInteractions(roomAccess);
    }

    @Test
    @DisplayName("Returns the total count of matching attachments")
    void getAttachmentInfoByRoomId_returnsTotalCount() {
      UUID file1Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      OffsetDateTime attachmentTimestamp = OffsetDateTime.now();
      when(fileMetadataRepository.getByRoomIdAndType(
              roomId.toString(), FileMetadataType.ATTACHMENT, 11, null, null))
          .thenReturn(
              List.of(
                  FileMetadataBuilder.create()
                      .id(file1Id.toString())
                      .name("image1.jpg")
                      .originalSize(0L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(attachmentTimestamp)
                      .updatedAt(attachmentTimestamp)
                      .build()));
      when(fileMetadataRepository.countByRoomIdAndType(
              roomId.toString(), FileMetadataType.ATTACHMENT, null))
          .thenReturn(42L);

      AttachmentsPage attachmentsPagination =
          attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, null, currentUser);

      assertEquals(42L, attachmentsPagination.total());
      assertEquals(1, attachmentsPagination.attachments().size());
      verify(fileMetadataRepository, times(1))
          .countByRoomIdAndType(roomId.toString(), FileMetadataType.ATTACHMENT, null);
    }

    @Test
    @DisplayName("Returns first page of attachments info of the required room")
    void getAttachmentInfoByRoomId_testOkFirstPage() throws Exception {
      UUID file1Id = UUID.randomUUID();
      UUID file2Id = UUID.randomUUID();
      UUID file3Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      OffsetDateTime attachmentTimestamp = OffsetDateTime.now();
      when(fileMetadataRepository.getByRoomIdAndType(
              roomId.toString(), FileMetadataType.ATTACHMENT, 3, null, null))
          .thenReturn(
              List.of(
                  FileMetadataBuilder.create()
                      .id(file1Id.toString())
                      .name("image1.jpg")
                      .originalSize(0L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(attachmentTimestamp.plusHours(2))
                      .updatedAt(attachmentTimestamp.plusHours(2))
                      .build(),
                  FileMetadataBuilder.create()
                      .id(file2Id.toString())
                      .name("image2.jpg")
                      .originalSize(0L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(attachmentTimestamp.plusHours(1))
                      .updatedAt(attachmentTimestamp.plusHours(1))
                      .build(),
                  FileMetadataBuilder.create()
                      .id(file3Id.toString())
                      .name("pdf1.pdf")
                      .originalSize(0L)
                      .mimeType("application/pdf")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user2Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(attachmentTimestamp)
                      .updatedAt(attachmentTimestamp)
                      .build()));
      AttachmentsPage attachmentsPagination =
          attachmentService.getAttachmentInfoByRoomId(roomId, 2, null, null, currentUser);

      assertEquals(2, attachmentsPagination.attachments().size());
      assertEquals(file1Id.toString(), attachmentsPagination.attachments().get(0).getId());
      assertEquals(file2Id.toString(), attachmentsPagination.attachments().get(1).getId());
      assertNotNull(attachmentsPagination.cursor());
      String expectedCursor =
          Base64.getEncoder()
              .encodeToString(
                  objectMapper.writeValueAsBytes(
                      PaginationFilter.create(
                          file2Id.toString(),
                          attachmentTimestamp.plusHours(1),
                          null,
                          "created_at",
                          "desc")));
      assertEquals(expectedCursor, attachmentsPagination.cursor());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verifyNoMoreInteractions(roomAccess);
    }

    @Test
    @DisplayName("Returns last page of attachments info of the required room")
    void getAttachmentInfoByRoomId_testOkLastPage() throws Exception {
      UUID file1Id = UUID.randomUUID();
      UUID file2Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      OffsetDateTime attachmentTimestamp = OffsetDateTime.now();
      PaginationFilter paginationFilter =
          PaginationFilter.create(file1Id.toString(), attachmentTimestamp.plusHours(1), null);
      String filter =
          Base64.getEncoder().encodeToString(objectMapper.writeValueAsBytes(paginationFilter));
      when(fileMetadataRepository.getByRoomIdAndType(
              eq(roomId.toString()),
              eq(FileMetadataType.ATTACHMENT),
              eq(3),
              any(PaginationFilter.class),
              isNull()))
          .thenReturn(
              List.of(
                  FileMetadataBuilder.create()
                      .id(file2Id.toString())
                      .name("pdf1.pdf")
                      .originalSize(0L)
                      .mimeType("application/pdf")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user2Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(attachmentTimestamp)
                      .updatedAt(attachmentTimestamp)
                      .build()));

      AttachmentsPage attachmentsPagination =
          attachmentService.getAttachmentInfoByRoomId(roomId, 2, filter, null, currentUser);

      assertEquals(1, attachmentsPagination.attachments().size());
      assertEquals(file2Id.toString(), attachmentsPagination.attachments().get(0).getId());
      assertNull(attachmentsPagination.cursor());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verifyNoMoreInteractions(roomAccess);
    }

    @Test
    @DisplayName(
        "Given a room identifier, if authenticated user isn't a room member then throws a"
            + " 'forbidden' exception")
    void getAttachmentInfoByRoomId_testAuthenticatedUserIsNotARoomMember() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      doThrow(
              new ForbiddenException(
                  String.format(
                      "User '%s' is not a member of room '%s'", currentUser.getId(), roomId)))
          .when(roomAccess)
          .requireMember(roomId, currentUser);

      assertThrows(
          ForbiddenException.class,
          () -> attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, null, currentUser));
    }

    @Test
    @DisplayName("Applies no visibility floor to the attachment filter")
    void getAttachmentInfoByRoomId_appliesNoVisibilityFloor() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      ArgumentCaptor<AttachmentFilter> captor = ArgumentCaptor.forClass(AttachmentFilter.class);
      when(fileMetadataRepository.getByRoomIdAndType(
              eq(roomId.toString()),
              eq(FileMetadataType.ATTACHMENT),
              eq(11),
              isNull(),
              captor.capture()))
          .thenReturn(List.of());
      AttachmentFilter filter = AttachmentFilter.create().minSize(1L);

      attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, filter, currentUser);

      assertSame(filter, captor.getValue());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verifyNoMoreInteractions(roomAccess);
    }

    @Test
    @DisplayName("Re throws the exception if the room was not found")
    void getAttachmentInfoByRoomId_testRoomNotFound() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      doThrow(new NotFoundException()).when(roomAccess).requireMember(roomId, currentUser);

      NotFoundException notFoundException =
          assertThrows(
              NotFoundException.class,
              () ->
                  attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, null, currentUser));
      assertEquals("Not Found - Not Found", notFoundException.getMessage());
    }

    @Test
    @DisplayName(
        "Given a room identifier, correctly returns an empty list when there isn't any attachment"
            + " of the required room")
    void getAttachmentInfoByRoomId_testNoAttachment() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      when(fileMetadataRepository.getByRoomIdAndType(
              roomId.toString(), FileMetadataType.ATTACHMENT, 11, null, null))
          .thenReturn(List.of());

      AttachmentsPage attachmentsPagination =
          attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, null, currentUser);

      assertNotNull(attachmentsPagination);
      assertEquals(0, attachmentsPagination.attachments().size());
      assertNull(attachmentsPagination.cursor());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verifyNoMoreInteractions(roomAccess);
    }
  }

  @Nested
  @DisplayName("Get attachment by id tests")
  class GetAttachmentByIdTests {

    @Test
    @DisplayName("Retrieves the specified attachments")
    void getAttachmentById_testOk() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user2Id);

      FileMetadata fileMetadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("image1.jpg")
              .originalSize(0L)
              .mimeType("image/jpg")
              .type(FileMetadataType.ATTACHMENT)
              .userId(user1Id.toString())
              .roomId(roomId.toString())
              .createdAt(OffsetDateTime.now())
              .updatedAt(OffsetDateTime.now())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(fileMetadata));

      when(storagesService.getFileStreamById(attachmentUuid.toString(), user1Id.toString()))
          .thenReturn(mock(InputStream.class));
      FileContentAndMetadata attachmentById =
          attachmentService.getAttachmentById(attachmentUuid, currentUser);

      assertNotNull(attachmentById);
      assertNotNull(attachmentById.getFileStream());
      assertNotNull(attachmentById.getMetadata());
      assertEquals(attachmentUuid.toString(), attachmentById.getMetadata().getId());
      verify(fileMetadataRepository, times(1)).getById(attachmentUuid.toString());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verify(storagesService, times(1))
          .getFileStreamById(attachmentUuid.toString(), user1Id.toString());
      verifyNoMoreInteractions(fileMetadataRepository, roomAccess, storagesService);
    }

    private FileContentAndMetadata attachmentWithContent(
        FileMetadataType type, InputStream stream) {
      UUID attachmentUuid = UUID.randomUUID();
      FileMetadata fileMetadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("image1.jpg")
              .originalSize(3L)
              .mimeType("image/jpg")
              .type(type)
              .userId(user1Id.toString())
              .roomId(roomId.toString())
              .createdAt(OffsetDateTime.now())
              .updatedAt(OffsetDateTime.now())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(fileMetadata));
      when(storagesService.getFileStreamById(attachmentUuid.toString(), user1Id.toString()))
          .thenReturn(stream);
      return attachmentService.getAttachmentById(attachmentUuid, UserPrincipal.create(user2Id));
    }

    @Test
    @DisplayName("A download is counted once its content has been written to the client")
    void getAttachmentById_countsTheDownloadWhenTheStreamCompletes() throws Exception {
      FileContentAndMetadata content =
          attachmentWithContent(
              FileMetadataType.ATTACHMENT, new ByteArrayInputStream(new byte[] {1, 2, 3}));

      assertEquals(0.0, downloads());
      content.write(new ByteArrayOutputStream());

      assertEquals(1.0, downloads());
    }

    @Test
    @DisplayName("A download that fails while streaming is not counted")
    void getAttachmentById_doesNotCountAFailedTransfer() throws Exception {
      InputStream failing = mock(InputStream.class);
      when(failing.read(any(byte[].class))).thenThrow(new IOException("connection reset"));
      FileContentAndMetadata content = attachmentWithContent(FileMetadataType.ATTACHMENT, failing);

      assertThrows(WebApplicationException.class, () -> content.write(new ByteArrayOutputStream()));

      assertEquals(0.0, downloads());
    }

    @Test
    @DisplayName("A room picture streamed through the same model is not an attachment download")
    void getAttachmentById_doesNotCountRoomPictures() throws Exception {
      FileContentAndMetadata content =
          attachmentWithContent(
              FileMetadataType.ROOM_AVATAR, new ByteArrayInputStream(new byte[] {1, 2, 3}));

      content.write(new ByteArrayOutputStream());

      assertEquals(0.0, downloads());
    }

    @Test
    @DisplayName("Throws an exception if the attachment is not found in our local db")
    void getAttachmentById_testNotFound() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      when(fileMetadataRepository.getById(attachmentUuid.toString())).thenReturn(Optional.empty());

      NotFoundException notFoundException =
          assertThrows(
              NotFoundException.class,
              () -> attachmentService.getAttachmentById(attachmentUuid, currentUser));
      assertEquals(
          String.format("Not Found - Attachment '%s' not found", attachmentUuid),
          notFoundException.getMessage());

      verify(fileMetadataRepository, times(1)).getById(attachmentUuid.toString());
      verifyNoMoreInteractions(fileMetadataRepository);
      verifyNoInteractions(roomAccess, storagesService);
    }

    @Test
    @DisplayName("Re throws an exception if the user is not part of the room")
    void getAttachmentById_testForbidden() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(
              Optional.of(
                  FileMetadataBuilder.create()
                      .id(attachmentUuid.toString())
                      .name("image1.jpg")
                      .originalSize(0L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(OffsetDateTime.now())
                      .updatedAt(OffsetDateTime.now())
                      .build()));
      doThrow(new ForbiddenException()).when(roomAccess).requireMember(roomId, currentUser);

      assertThrows(
          ForbiddenException.class,
          () -> attachmentService.getAttachmentById(attachmentUuid, currentUser));

      verify(fileMetadataRepository, times(1)).getById(attachmentUuid.toString());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verifyNoMoreInteractions(fileMetadataRepository, roomAccess);
      verifyNoInteractions(storagesService);
    }

    @Test
    @DisplayName("Re throws an exception if the room is not found")
    void getAttachmentById_testRoomNotFound() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(
              Optional.of(
                  FileMetadataBuilder.create()
                      .id(attachmentUuid.toString())
                      .name("image1.jpg")
                      .originalSize(0L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(OffsetDateTime.now())
                      .updatedAt(OffsetDateTime.now())
                      .build()));
      doThrow(new NotFoundException()).when(roomAccess).requireMember(roomId, currentUser);

      NotFoundException notFoundException =
          assertThrows(
              NotFoundException.class,
              () -> attachmentService.getAttachmentById(attachmentUuid, currentUser));
      assertEquals("Not Found - Not Found", notFoundException.getMessage());

      verify(fileMetadataRepository, times(1)).getById(attachmentUuid.toString());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verifyNoMoreInteractions(fileMetadataRepository, roomAccess);
      verifyNoInteractions(storagesService);
    }

    @Test
    @DisplayName("Re throws an exception if storages service throws an exception")
    void getAttachmentById_testStorageException() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(
              Optional.of(
                  FileMetadataBuilder.create()
                      .id(attachmentUuid.toString())
                      .name("image1.jpg")
                      .originalSize(0L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(OffsetDateTime.now())
                      .updatedAt(OffsetDateTime.now())
                      .build()));

      when(storagesService.getFileStreamById(attachmentUuid.toString(), user1Id.toString()))
          .thenThrow(new StorageException());
      assertThrows(
          StorageException.class,
          () -> attachmentService.getAttachmentById(attachmentUuid, currentUser));

      verify(fileMetadataRepository, times(1)).getById(attachmentUuid.toString());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verify(storagesService, times(1))
          .getFileStreamById(attachmentUuid.toString(), user1Id.toString());
      verifyNoMoreInteractions(fileMetadataRepository, roomAccess, storagesService);
    }
  }

  @Nested
  @DisplayName("Get attachment info by id")
  class GetAttachmentInfoByIdTests {

    @Test
    @DisplayName("Returns the attachment info")
    void getAttachmentInfoById_testOk() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      FileMetadata metadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("test.pdf")
              .originalSize(0L)
              .mimeType("application/pdf")
              .type(FileMetadataType.ATTACHMENT)
              .userId(user1Id.toString())
              .roomId(roomId.toString())
              .createdAt(OffsetDateTime.now())
              .updatedAt(OffsetDateTime.now())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(metadata));

      FileMetadata attachmentInfo =
          attachmentService.getAttachmentInfoById(attachmentUuid, currentUser);

      assertNotNull(attachmentInfo);
      assertEquals(attachmentUuid.toString(), attachmentInfo.getId());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verifyNoMoreInteractions(roomAccess);
    }

    @Test
    @DisplayName("Throws an exception if the file is not found")
    void getAttachmentInfoById_testNotFound() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      when(fileMetadataRepository.getById(attachmentUuid.toString())).thenReturn(Optional.empty());

      NotFoundException notFoundException =
          assertThrows(
              NotFoundException.class,
              () -> attachmentService.getAttachmentInfoById(attachmentUuid, currentUser));
      assertEquals(
          String.format("Not Found - Attachment '%s' not found", attachmentUuid),
          notFoundException.getMessage());
    }

    @Test
    @DisplayName("Re throws an exception if the user is not a room member")
    void getAttachmentInfoById_testForbidden() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      FileMetadata metadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("test.pdf")
              .originalSize(0L)
              .mimeType("application/pdf")
              .type(FileMetadataType.ATTACHMENT)
              .userId(user1Id.toString())
              .roomId(roomId.toString())
              .createdAt(OffsetDateTime.now())
              .updatedAt(OffsetDateTime.now())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(metadata));
      doThrow(new ForbiddenException()).when(roomAccess).requireMember(roomId, currentUser);

      assertThrows(
          ForbiddenException.class,
          () -> attachmentService.getAttachmentInfoById(attachmentUuid, currentUser));
    }

    @Test
    @DisplayName("Re throws an exception if the room is not found")
    void getAttachmentInfoById_testRoomNotFound() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      FileMetadata metadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("test.pdf")
              .originalSize(0L)
              .mimeType("application/pdf")
              .type(FileMetadataType.ATTACHMENT)
              .userId(user1Id.toString())
              .roomId(roomId.toString())
              .createdAt(OffsetDateTime.now())
              .updatedAt(OffsetDateTime.now())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(metadata));
      doThrow(new NotFoundException()).when(roomAccess).requireMember(roomId, currentUser);

      NotFoundException notFoundException =
          assertThrows(
              NotFoundException.class,
              () -> attachmentService.getAttachmentInfoById(attachmentUuid, currentUser));
      assertEquals("Not Found - Not Found", notFoundException.getMessage());
    }
  }

  @Nested
  @DisplayName("Add attachment tests")
  class AddAttachmentTests {

    @Test
    @DisplayName("Creates the attachment and returns it")
    void addAttachment_testOk() {
      UUID attachmentUuid = UUID.randomUUID();
      OffsetDateTime attachmentDate = OffsetDateTime.parse("2022-01-01T00:00:00Z");
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      InputStream fileStream = mock(InputStream.class);
      when(messageWriteRepository.sendMessage(
              anyString(), anyString(), anyString(), anyString(), any(), anyString()))
          .thenReturn(
              new MessageWriteRepository.SendResult(
                  MessageWriteRepository.SendStatus.SENT,
                  MESSAGE_ID,
                  OffsetDateTime.parse("2022-01-01T00:00:00Z")));
      try (MockedStatic<UUID> uuid = Mockito.mockStatic(UUID.class, Mockito.CALLS_REAL_METHODS)) {
        uuid.when(UUID::randomUUID).thenReturn(attachmentUuid);

        Message created =
            attachmentService.addAttachment(
                roomId,
                fileStream,
                "application/pdf",
                1024L,
                "temp.pdf",
                "description",
                null,
                null,
                null,
                MESSAGE_ID,
                currentUser);

        assertEquals(MESSAGE_ID, created.getId());
        assertEquals(roomId.toString(), created.getRoomId());
        assertEquals(user1Id.toString(), created.getSenderId());
        assertEquals("description", created.getText());
        assertEquals(attachmentUuid.toString(), created.getAttachmentId());
        assertEquals(attachmentDate, created.getCreatedAt());
      }

      verify(storagesService, times(1))
          .saveFile(fileStream, attachmentUuid.toString(), currentUser.getId(), 1024L);
      verifyNoInteractions(roomAccess);
      verifyNoMoreInteractions(storagesService);
    }

    @Test
    @DisplayName("Re throws an exception if storages service throws an exception")
    void addAttachment_testStorageException() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      InputStream fileStream = mock(InputStream.class);
      doThrow(new StorageException())
          .when(storagesService)
          .saveFile(fileStream, attachmentUuid.toString(), user1Id.toString(), 1024L);
      try (MockedStatic<UUID> uuid = Mockito.mockStatic(UUID.class)) {
        uuid.when(UUID::randomUUID).thenReturn(attachmentUuid);
        uuid.when(() -> UUID.fromString(user1Id.toString())).thenReturn(user1Id);
        assertThrows(
            StorageException.class,
            () ->
                attachmentService.addAttachment(
                    roomId,
                    fileStream,
                    "application/pdf",
                    1024L,
                    "temp.pdf",
                    "description",
                    null,
                    null,
                    null,
                    MESSAGE_ID,
                    currentUser));
      }

      verify(storagesService, times(1))
          .saveFile(fileStream, attachmentUuid.toString(), currentUser.getId(), 1024L);
      verifyNoInteractions(roomAccess);
      verifyNoMoreInteractions(storagesService, fileMetadataRepository);
    }

    @Test
    @DisplayName("Creates the message with the id given by the caller")
    void addAttachment_usesTheGivenMessageId() throws Exception {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      when(messageWriteRepository.sendMessage(
              anyString(), anyString(), anyString(), anyString(), any(), anyString()))
          .thenReturn(
              new MessageWriteRepository.SendResult(
                  MessageWriteRepository.SendStatus.SENT,
                  MESSAGE_ID,
                  OffsetDateTime.parse("2022-01-01T00:00:00Z")));

      Message created =
          attachmentService.addAttachment(
              roomId,
              mock(InputStream.class),
              "application/pdf",
              1024L,
              "temp.pdf",
              null,
              null,
              null,
              "t-1",
              MESSAGE_ID,
              currentUser);

      verify(messageWriteRepository)
          .sendMessage(
              eq(roomId.toString()),
              eq(user1Id.toString()),
              eq(""),
              eq(MESSAGE_ID),
              isNull(),
              anyString());
      verify(broadcaster).broadcast(eq(roomId.toString()), any(), eq("t-1"));
      assertEquals(MESSAGE_ID, created.getId());
    }
  }

  @Nested
  @DisplayName("Add attachment failure tests")
  class AddAttachmentFailureTests {

    @Test
    @DisplayName(
        "When the message cannot be sent the stored blob is deleted and the error rethrown")
    void addAttachment_sendFailureDeletesTheBlob() throws Exception {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      UUID attachmentUuid = UUID.randomUUID();
      when(messageWriteRepository.sendMessage(
              anyString(), anyString(), anyString(), anyString(), any(), anyString()))
          .thenReturn(
              MessageWriteRepository.SendResult.rejected(
                  MessageWriteRepository.SendStatus.REPLY_NOT_FOUND));

      try (MockedStatic<UUID> uuid = Mockito.mockStatic(UUID.class, Mockito.CALLS_REAL_METHODS)) {
        uuid.when(UUID::randomUUID).thenReturn(attachmentUuid);
        assertThrows(
            NotFoundException.class,
            () ->
                attachmentService.addAttachment(
                    roomId,
                    mock(InputStream.class),
                    "application/pdf",
                    1024L,
                    "temp.pdf",
                    "",
                    REPLY_ID,
                    null,
                    null,
                    MESSAGE_ID,
                    currentUser));
      }

      verify(storagesService, times(1))
          .saveFile(
              any(InputStream.class),
              eq(attachmentUuid.toString()),
              eq(user1Id.toString()),
              eq(1024L));
      verify(storagesService, times(1)).deleteFile(attachmentUuid.toString(), user1Id.toString());
      verify(fileMetadataRepository).save(any(FileMetadata.class));
      verify(fileMetadataRepository).delete(any(FileMetadata.class));
      verify(broadcaster, never()).broadcast(anyString(), any(), any());
    }

    @Test
    @DisplayName("A broadcast failure after the insert keeps the blob and the message")
    void addAttachment_broadcastFailureKeepsTheUpload() throws Exception {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      when(messageWriteRepository.sendMessage(
              anyString(), anyString(), anyString(), anyString(), any(), anyString()))
          .thenReturn(
              new MessageWriteRepository.SendResult(
                  MessageWriteRepository.SendStatus.SENT,
                  MESSAGE_ID,
                  OffsetDateTime.parse("2022-01-01T00:00:00Z")));
      doThrow(new IllegalStateException("broker down"))
          .when(broadcaster)
          .broadcast(anyString(), any(), any());

      Message created =
          assertDoesNotThrow(
              () ->
                  attachmentService.addAttachment(
                      roomId,
                      mock(InputStream.class),
                      "application/pdf",
                      1024L,
                      "temp.pdf",
                      "",
                      null,
                      null,
                      null,
                      MESSAGE_ID,
                      currentUser));

      assertEquals(MESSAGE_ID, created.getId());
      verify(storagesService, never()).deleteFile(anyString(), anyString());
      verify(fileMetadataRepository, never()).delete(any(FileMetadata.class));
    }

    @Test
    @DisplayName("A failure while building the broadcast payload keeps the blob and the message")
    void addAttachment_payloadFailureKeepsTheUpload() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      when(messageWriteRepository.sendMessage(
              anyString(), anyString(), anyString(), anyString(), any(), anyString()))
          .thenReturn(
              new MessageWriteRepository.SendResult(
                  MessageWriteRepository.SendStatus.SENT,
                  MESSAGE_ID,
                  OffsetDateTime.parse("2022-01-01T00:00:00Z")));
      when(messageRepository.getById(REPLY_ID)).thenThrow(new IllegalStateException("db down"));

      assertDoesNotThrow(
          () ->
              attachmentService.addAttachment(
                  roomId,
                  mock(InputStream.class),
                  "application/pdf",
                  1024L,
                  "temp.pdf",
                  "",
                  REPLY_ID,
                  null,
                  null,
                  MESSAGE_ID,
                  currentUser));

      verify(storagesService, never()).deleteFile(anyString(), anyString());
      verify(fileMetadataRepository, never()).delete(any(FileMetadata.class));
    }
  }

  @Nested
  @DisplayName("Attachment message tests")
  class AttachmentMessageTests {

    private Message send(String replyId) {
      UserPrincipal sender = UserPrincipal.create(user1Id);
      return attachmentService.addAttachment(
          roomId,
          mock(InputStream.class),
          "image/png",
          10L,
          "f.png",
          "",
          replyId,
          null,
          null,
          MESSAGE_ID,
          sender);
    }

    private void stubInsertOk() {
      when(messageWriteRepository.sendMessage(
              anyString(), anyString(), anyString(), anyString(), any(), anyString()))
          .thenReturn(
              new MessageWriteRepository.SendResult(
                  MessageWriteRepository.SendStatus.SENT,
                  MESSAGE_ID,
                  OffsetDateTime.parse("2026-01-01T10:00:00Z")));
    }

    @Test
    void savesTheMetadataBeforeTheMessageIsInsertedAndBroadcast() throws Exception {
      stubInsertOk();

      Message sent = send(null);

      InOrder order = inOrder(fileMetadataRepository, messageWriteRepository, broadcaster);
      ArgumentCaptor<FileMetadata> metadata = ArgumentCaptor.forClass(FileMetadata.class);
      order.verify(fileMetadataRepository).save(metadata.capture());
      order
          .verify(messageWriteRepository)
          .sendMessage(anyString(), anyString(), anyString(), anyString(), any(), anyString());
      order.verify(broadcaster).broadcast(anyString(), any(), any());
      assertEquals(roomId.toString(), metadata.getValue().getRoomId());
      assertEquals(sent.getId(), metadata.getValue().getMessageId());
      assertEquals(sent.getAttachmentId(), metadata.getValue().getId());
    }

    @Test
    void deletesTheMetadataWhenTheSendFailsOnReplyTarget() throws Exception {
      when(messageWriteRepository.sendMessage(
              anyString(), anyString(), anyString(), anyString(), any(), anyString()))
          .thenReturn(
              MessageWriteRepository.SendResult.rejected(
                  MessageWriteRepository.SendStatus.REPLY_NOT_FOUND));

      assertThrows(NotFoundException.class, () -> send(REPLY_ID));

      verify(fileMetadataRepository).delete(any(FileMetadata.class));
      verify(broadcaster, never()).broadcast(anyString(), any(), any());
    }

    @Test
    void deletesTheMetadataWhenTheSenderIsNotAMember() {
      when(messageWriteRepository.sendMessage(
              anyString(), anyString(), anyString(), anyString(), any(), anyString()))
          .thenReturn(
              MessageWriteRepository.SendResult.rejected(
                  MessageWriteRepository.SendStatus.NOT_MEMBER));

      assertThrows(ForbiddenException.class, () -> send(null));

      verify(fileMetadataRepository).delete(any(FileMetadata.class));
    }

    private TimelineMessageDto broadcastReplyingTo(Message replied) throws Exception {
      stubInsertOk();
      when(messageRepository.getById(replied.getId())).thenReturn(Optional.of(replied));

      send(replied.getId());

      ArgumentCaptor<TimelineMessageDto> sent = ArgumentCaptor.forClass(TimelineMessageDto.class);
      verify(broadcaster).broadcast(eq(roomId.toString()), sent.capture(), isNull());
      assertEquals(replied.getId(), sent.getValue().getReplyToId());
      assertNotNull(sent.getValue().getRepliedMessage());
      return sent.getValue().getRepliedMessage();
    }

    @Test
    void embedsTheEditedInfoOfTheRepliedMessage() throws Exception {
      OffsetDateTime editedAt = OffsetDateTime.parse("2026-01-01T09:30:00Z");
      Message replied = mock(Message.class);
      when(replied.getId()).thenReturn(REPLY_ID);
      when(replied.getRoomId()).thenReturn(roomId.toString());
      when(replied.getSenderId()).thenReturn("other");
      when(replied.getText()).thenReturn("new text");
      when(replied.getCreatedAt()).thenReturn(OffsetDateTime.parse("2026-01-01T09:00:00Z"));
      when(replied.isEdited()).thenReturn(true);
      when(replied.getUpdatedAt()).thenReturn(editedAt);

      TimelineMessageDto repliedDto = broadcastReplyingTo(replied);

      assertEquals(editedAt, repliedDto.getEditedInfo().getEditedAt());
      assertEquals("new text", repliedDto.getText());
    }

    @Test
    void embedsTheDeletedInfoOfTheRepliedMessage() throws Exception {
      OffsetDateTime deletedAt = OffsetDateTime.parse("2026-01-01T09:30:00Z");
      Message replied =
          Message.create()
              .id(REPLY_ID)
              .roomId(roomId.toString())
              .senderId("other")
              .text("")
              .deleted(true)
              .deletedAt(deletedAt)
              .createdAt(OffsetDateTime.parse("2026-01-01T09:00:00Z"));

      TimelineMessageDto repliedDto = broadcastReplyingTo(replied);

      assertEquals("other", repliedDto.getDeletedInfo().getDeletedBy());
      assertEquals(deletedAt, repliedDto.getDeletedInfo().getDeletedAt());
    }

    @Test
    void embedsTheForwardedInfoOfTheRepliedMessage() throws Exception {
      OffsetDateTime originalSentAt = OffsetDateTime.parse("2025-12-31T08:00:00Z");
      Message replied =
          Message.create()
              .id(REPLY_ID)
              .roomId(roomId.toString())
              .senderId("forwarder")
              .text("hello")
              .forwarded(true)
              .forwardedSenderId("author")
              .forwardedAt(originalSentAt)
              .createdAt(OffsetDateTime.parse("2026-01-01T09:00:00Z"));

      TimelineMessageDto repliedDto = broadcastReplyingTo(replied);

      assertEquals("author", repliedDto.getForwardedInfo().getOriginalSenderId());
      assertEquals(originalSentAt, repliedDto.getForwardedInfo().getOriginalSentAt());
    }
  }

  @Nested
  @DisplayName("Delete attachment tests")
  class DeleteAttachmentTests {

    @Test
    @DisplayName("Correctly deletes the attachment by its owner")
    void deleteAttachment_testOkByAttachmentOwner() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user2Id);
      FileMetadata expectedMetadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("temp.pdf")
              .mimeType("application/pdf")
              .type(FileMetadataType.ATTACHMENT)
              .userId(user2Id.toString())
              .roomId(roomId.toString())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(expectedMetadata));

      attachmentService.deleteAttachment(attachmentUuid, currentUser);

      verify(fileMetadataRepository, times(1)).getById(attachmentUuid.toString());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verify(storagesService, times(1)).deleteFile(attachmentUuid.toString(), user2Id.toString());
      verify(fileMetadataRepository, times(1)).delete(expectedMetadata);
      verifyNoMoreInteractions(fileMetadataRepository, roomAccess, storagesService);
      verifyNoInteractions(previewClient);
    }

    @Test
    @DisplayName("Deleting a video attachment asynchronously deletes its preview")
    void deleteAttachment_videoTriggersAsyncPreviewDelete() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user2Id);
      FileMetadata expectedMetadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("clip.mp4")
              .mimeType("video/mp4")
              .type(FileMetadataType.ATTACHMENT)
              .userId(user2Id.toString())
              .roomId(roomId.toString())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(expectedMetadata));

      attachmentService.deleteAttachment(attachmentUuid, currentUser);

      ArgumentCaptor<Query> parametersCapture = ArgumentCaptor.forClass(Query.class);
      verify(previewClient, timeout(1000)).deleteVideoPreview(parametersCapture.capture());
      assertEquals(attachmentUuid.toString(), parametersCapture.getValue().getFileId());
      assertEquals(user2Id.toString(), parametersCapture.getValue().getOwnerId());
    }

    @Test
    @DisplayName("Delete still succeeds even if the async preview delete call fails")
    void deleteAttachment_previewDeleteFailureDoesNotFailDelete() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user2Id);
      FileMetadata expectedMetadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("clip.mp4")
              .mimeType("video/mp4")
              .type(FileMetadataType.ATTACHMENT)
              .userId(user2Id.toString())
              .roomId(roomId.toString())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(expectedMetadata));
      doThrow(new RuntimeException("previewer unreachable"))
          .when(previewClient)
          .deleteVideoPreview(any());

      attachmentService.deleteAttachment(attachmentUuid, currentUser);

      verify(fileMetadataRepository, times(1)).delete(expectedMetadata);
      verify(previewClient, timeout(1000)).deleteVideoPreview(any());
    }

    @Test
    @DisplayName("Throws a forbidden exception if a room owner deletes another user's attachment")
    void deleteAttachment_roomOwnerIsNotUploader() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      FileMetadata expectedMetadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("temp.pdf")
              .mimeType("application/pdf")
              .type(FileMetadataType.ATTACHMENT)
              .userId(user2Id.toString())
              .roomId(roomId.toString())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(expectedMetadata));

      assertThrows(
          ForbiddenException.class,
          () -> attachmentService.deleteAttachment(attachmentUuid, currentUser));

      verify(fileMetadataRepository, times(1)).getById(attachmentUuid.toString());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verifyNoMoreInteractions(fileMetadataRepository, roomAccess, storagesService);
    }

    @Test
    @DisplayName("Throws a not found exception if the file was not found")
    void deleteAttachment_testFileNotFound() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      when(fileMetadataRepository.getById(attachmentUuid.toString())).thenReturn(Optional.empty());

      assertThrows(
          NotFoundException.class,
          () -> attachmentService.deleteAttachment(attachmentUuid, currentUser));

      verify(fileMetadataRepository, times(1)).getById(attachmentUuid.toString());
      verifyNoMoreInteractions(fileMetadataRepository, roomAccess, storagesService);
    }

    @Test
    @DisplayName("Re throws the exception if the room was not found")
    void deleteAttachment_testRoomNotFound() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      FileMetadata expectedMetadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("temp.pdf")
              .mimeType("application/pdf")
              .type(FileMetadataType.ATTACHMENT)
              .userId(user2Id.toString())
              .roomId(roomId.toString())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(expectedMetadata));
      doThrow(new NotFoundException()).when(roomAccess).requireMember(roomId, currentUser);

      assertThrows(
          NotFoundException.class,
          () -> attachmentService.deleteAttachment(attachmentUuid, currentUser));

      verify(fileMetadataRepository, times(1)).getById(attachmentUuid.toString());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verifyNoMoreInteractions(fileMetadataRepository, roomAccess, storagesService);
    }

    @Test
    @DisplayName("Re throws an exception when storages throws an exception")
    void deleteAttachment_testStoragesThrowsError() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user2Id);
      FileMetadata expectedMetadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("temp.pdf")
              .mimeType("application/pdf")
              .type(FileMetadataType.ATTACHMENT)
              .userId(user2Id.toString())
              .roomId(roomId.toString())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(expectedMetadata));
      doThrow(new StorageException())
          .when(storagesService)
          .deleteFile(attachmentUuid.toString(), user2Id.toString());

      assertThrows(
          StorageException.class,
          () -> attachmentService.deleteAttachment(attachmentUuid, currentUser));

      verify(fileMetadataRepository, times(1)).getById(attachmentUuid.toString());
      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verify(storagesService, times(1)).deleteFile(attachmentUuid.toString(), user2Id.toString());
      verifyNoMoreInteractions(fileMetadataRepository, roomAccess, storagesService);
    }

    @Test
    @DisplayName("Throws a forbidden exception if authenticated user isn't attachment owner")
    void deleteAttachment_testAuthenticatedUserIsNotAttachmentOwner() {
      UUID attachmentUuid = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user3Id);
      FileMetadata expectedMetadata =
          FileMetadataBuilder.create()
              .id(attachmentUuid.toString())
              .name("temp.pdf")
              .mimeType("application/pdf")
              .type(FileMetadataType.ATTACHMENT)
              .userId(user2Id.toString())
              .roomId(roomId.toString())
              .build();
      when(fileMetadataRepository.getById(attachmentUuid.toString()))
          .thenReturn(Optional.of(expectedMetadata));

      assertThrows(
          ForbiddenException.class,
          () -> attachmentService.deleteAttachment(attachmentUuid, currentUser));
    }
  }

  @Nested
  @DisplayName("Bulk delete room attachments tests")
  class BulkDeleteRoomAttachmentsTests {

    @Test
    @DisplayName("Room member successfully bulk-deletes their own attachments in the room")
    void bulkDeleteRoomAttachments_testOk() {
      UUID file1Id = UUID.randomUUID();
      UUID file2Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user2Id);
      when(fileMetadataRepository.getIdsByIdsAndRoomIdAndUserId(
              List.of(file1Id.toString(), file2Id.toString()),
              roomId.toString(),
              user2Id.toString()))
          .thenReturn(List.of(file1Id.toString(), file2Id.toString()));
      // deleteFileList returns the FAILED ids; empty => all succeeded
      when(storagesService.deleteFileList(
              List.of(file1Id.toString(), file2Id.toString()), user2Id.toString()))
          .thenReturn(List.of());

      BulkDeleteResult result =
          attachmentService.bulkDeleteRoomAttachments(
              roomId, List.of(file1Id, file2Id), currentUser);

      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verify(fileMetadataRepository, times(1))
          .getIdsByIdsAndRoomIdAndUserId(
              List.of(file1Id.toString(), file2Id.toString()),
              roomId.toString(),
              user2Id.toString());
      verify(storagesService, times(1))
          .deleteFileList(List.of(file1Id.toString(), file2Id.toString()), user2Id.toString());
      verify(fileMetadataRepository, times(1))
          .deleteByIds(List.of(file1Id.toString(), file2Id.toString()));
      verifyNoMoreInteractions(roomAccess, fileMetadataRepository, storagesService);
      verify(previewClient, timeout(1000).times(2)).deleteVideoPreview(any());
      assertEquals(List.of(file1Id, file2Id), result.successIds());
      assertEquals(List.of(), result.failedIds());
    }

    @Test
    @DisplayName("Returns partial success when some attachments fail to delete from storage")
    void bulkDeleteRoomAttachments_partialFailure() {
      UUID file1Id = UUID.randomUUID();
      UUID file2Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user2Id);
      when(fileMetadataRepository.getIdsByIdsAndRoomIdAndUserId(
              List.of(file1Id.toString(), file2Id.toString()),
              roomId.toString(),
              user2Id.toString()))
          .thenReturn(List.of(file1Id.toString(), file2Id.toString()));
      // deleteFileList returns the FAILED ids; file2 failed => file1 succeeded
      when(storagesService.deleteFileList(
              List.of(file1Id.toString(), file2Id.toString()), user2Id.toString()))
          .thenReturn(List.of(file2Id.toString()));

      BulkDeleteResult result =
          attachmentService.bulkDeleteRoomAttachments(
              roomId, List.of(file1Id, file2Id), currentUser);

      verify(fileMetadataRepository, times(1)).deleteByIds(List.of(file1Id.toString()));
      assertEquals(List.of(file1Id), result.successIds());
      assertEquals(List.of(file2Id), result.failedIds());
    }

    @Test
    @DisplayName("Throws ForbiddenException when user is not a room member")
    void bulkDeleteRoomAttachments_testNotMember() {
      UUID file1Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user3Id);
      doThrow(new ForbiddenException()).when(roomAccess).requireMember(roomId, currentUser);

      assertThrows(
          ForbiddenException.class,
          () -> attachmentService.bulkDeleteRoomAttachments(roomId, List.of(file1Id), currentUser));

      verify(roomAccess, times(1)).requireMember(roomId, currentUser);
      verifyNoInteractions(fileMetadataRepository, storagesService);
    }

    @Test
    @DisplayName(
        "Throws ForbiddenException when attachments are not found, not in room, or not owned")
    void bulkDeleteRoomAttachments_testAccessDenied() {
      UUID file1Id = UUID.randomUUID();
      UUID file2Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user2Id);
      when(fileMetadataRepository.getIdsByIdsAndRoomIdAndUserId(
              List.of(file1Id.toString(), file2Id.toString()),
              roomId.toString(),
              user2Id.toString()))
          .thenReturn(List.of(file1Id.toString()));

      assertThrows(
          ForbiddenException.class,
          () ->
              attachmentService.bulkDeleteRoomAttachments(
                  roomId, List.of(file1Id, file2Id), currentUser));

      verify(fileMetadataRepository, times(1))
          .getIdsByIdsAndRoomIdAndUserId(
              List.of(file1Id.toString(), file2Id.toString()),
              roomId.toString(),
              user2Id.toString());
      verifyNoInteractions(storagesService);
      verifyNoMoreInteractions(fileMetadataRepository);
    }
  }

  @Nested
  @DisplayName("Delete attachment files tests")
  class DeleteAttachmentFilesTests {

    @Test
    @DisplayName("Deletes the stored files and leaves the metadata untouched")
    void deleteAttachmentFiles_testOk() {
      String file1Id = UUID.randomUUID().toString();
      String file2Id = UUID.randomUUID().toString();
      when(storagesService.deleteFileList(List.of(file1Id, file2Id), user1Id.toString()))
          .thenReturn(List.of(file2Id));

      attachmentService.deleteAttachmentFiles(
          List.of(file1Id, file2Id), UserPrincipal.create(user1Id));

      verify(storagesService, times(1))
          .deleteFileList(List.of(file1Id, file2Id), user1Id.toString());
      verifyNoMoreInteractions(storagesService, fileMetadataRepository);
    }

    @Test
    @DisplayName("Does nothing when there are no files")
    void deleteAttachmentFiles_noFiles() {
      attachmentService.deleteAttachmentFiles(List.of(), UserPrincipal.create(user1Id));

      verifyNoInteractions(storagesService, fileMetadataRepository, previewClient);
    }

    @Test
    @DisplayName("Does not propagate a storage failure")
    void deleteAttachmentFiles_storageFails() {
      String fileId = UUID.randomUUID().toString();
      when(storagesService.deleteFileList(List.of(fileId), user1Id.toString()))
          .thenThrow(new StorageException("storage down"));

      assertDoesNotThrow(
          () ->
              attachmentService.deleteAttachmentFiles(
                  List.of(fileId), UserPrincipal.create(user1Id)));

      verifyNoInteractions(fileMetadataRepository, previewClient);
    }
  }

  @Nested
  @DisplayName("Delete attachments by ids tests")
  class DeleteAttachmentsByIdsTests {

    @Test
    @DisplayName("Correctly deletes all room attachments")
    void deleteAttachmentsByIds_testOk() {
      String file1Id = UUID.randomUUID().toString();
      String file2Id = UUID.randomUUID().toString();

      // deleteFileList returns the FAILED ids; empty => all succeeded
      when(storagesService.deleteFileList(List.of(file1Id, file2Id), user1Id.toString()))
          .thenReturn(List.of());

      attachmentService.deleteAttachmentsByIds(
          List.of(file1Id, file2Id), UserPrincipal.create(user1Id));

      verify(storagesService, times(1))
          .deleteFileList(List.of(file1Id, file2Id), user1Id.toString());
      verify(fileMetadataRepository, times(1)).deleteByIds(List.of(file1Id, file2Id));
      verifyNoMoreInteractions(storagesService, fileMetadataRepository);
      verify(previewClient, timeout(1000).times(2)).deleteVideoPreview(any());
    }

    @Test
    @DisplayName("Only deletes room's attachments deleted also from storage service")
    void deleteAttachmentsByIds_onlyFilesDeletedAlsoFromStorageService() {
      String file1Id = UUID.randomUUID().toString();
      String file2Id = UUID.randomUUID().toString();

      // deleteFileList returns the FAILED ids; file2 failed => only file1 deleted from storage
      when(storagesService.deleteFileList(List.of(file1Id, file2Id), user1Id.toString()))
          .thenReturn(List.of(file2Id));

      attachmentService.deleteAttachmentsByIds(
          List.of(file1Id, file2Id), UserPrincipal.create(user1Id));

      verify(storagesService, times(1))
          .deleteFileList(List.of(file1Id, file2Id), user1Id.toString());
      verify(fileMetadataRepository, times(1)).deleteByIds(List.of(file1Id));
      verifyNoMoreInteractions(storagesService, fileMetadataRepository);
    }

    @Test
    @DisplayName("Correctly deletes no attachments if storage service fails")
    void deleteAttachmentsByIds_storageServiceFailed() {
      String file1Id = UUID.randomUUID().toString();
      String file2Id = UUID.randomUUID().toString();

      when(storagesService.deleteFileList(List.of(file1Id, file2Id), user1Id.toString()))
          .thenThrow(StorageException.class);

      attachmentService.deleteAttachmentsByIds(
          List.of(file1Id, file2Id), UserPrincipal.create(user1Id));

      verify(storagesService, times(1))
          .deleteFileList(List.of(file1Id, file2Id), user1Id.toString());
      verifyNoMoreInteractions(storagesService, fileMetadataRepository);
    }
  }

  @Nested
  @DisplayName("Get attachment info by room id with filters tests")
  class GetAttachmentInfoWithFiltersTests {

    @Test
    @DisplayName("Returns only attachments uploaded by the specified user")
    void getAttachmentInfoByRoomId_withUserIdFilter() {
      UUID file1Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      OffsetDateTime ts = OffsetDateTime.now();
      AttachmentFilter filter = AttachmentFilter.create().userId(user2Id.toString());
      when(fileMetadataRepository.getByRoomIdAndType(
              eq(roomId.toString()),
              eq(FileMetadataType.ATTACHMENT),
              eq(11),
              isNull(),
              any(AttachmentFilter.class)))
          .thenReturn(
              List.of(
                  FileMetadataBuilder.create()
                      .id(file1Id.toString())
                      .name("image1.jpg")
                      .originalSize(1024L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user2Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(ts)
                      .updatedAt(ts)
                      .build()));
      when(fileMetadataRepository.countByRoomIdAndType(
              eq(roomId.toString()), eq(FileMetadataType.ATTACHMENT), any(AttachmentFilter.class)))
          .thenReturn(1L);

      AttachmentsPage result =
          attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, filter, currentUser);

      assertEquals(1, result.attachments().size());
      assertEquals(1L, result.total());
      assertEquals(user2Id.toString(), result.attachments().get(0).getUserId());
      assertNull(result.cursor());
    }

    @Test
    @DisplayName("Returns only attachments matching the exact MIME type")
    void getAttachmentInfoByRoomId_withMimeTypeExactFilter() {
      UUID file1Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      OffsetDateTime ts = OffsetDateTime.now();
      AttachmentFilter attachFilter = AttachmentFilter.create().mimeType("application/pdf");
      when(fileMetadataRepository.getByRoomIdAndType(
              eq(roomId.toString()),
              eq(FileMetadataType.ATTACHMENT),
              eq(11),
              isNull(),
              any(AttachmentFilter.class)))
          .thenReturn(
              List.of(
                  FileMetadataBuilder.create()
                      .id(file1Id.toString())
                      .name("doc.pdf")
                      .originalSize(2048L)
                      .mimeType("application/pdf")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(ts)
                      .updatedAt(ts)
                      .build()));

      AttachmentsPage result =
          attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, attachFilter, currentUser);

      assertEquals(1, result.attachments().size());
      assertEquals("application/pdf", result.attachments().get(0).getMimeType());
    }

    @Test
    @DisplayName("Returns attachments within the specified timestamp range")
    void getAttachmentInfoByRoomId_withTimestampRange() {
      UUID file1Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      OffsetDateTime base = OffsetDateTime.now();
      AttachmentFilter attachFilter =
          AttachmentFilter.create().createdAfter(base.minusDays(1)).createdBefore(base.plusDays(1));
      when(fileMetadataRepository.getByRoomIdAndType(
              eq(roomId.toString()),
              eq(FileMetadataType.ATTACHMENT),
              eq(11),
              isNull(),
              any(AttachmentFilter.class)))
          .thenReturn(
              List.of(
                  FileMetadataBuilder.create()
                      .id(file1Id.toString())
                      .name("image.jpg")
                      .originalSize(1024L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(base)
                      .updatedAt(base)
                      .build()));

      AttachmentsPage result =
          attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, attachFilter, currentUser);

      assertEquals(1, result.attachments().size());
    }

    @Test
    @DisplayName("Returns attachments within the specified size range")
    void getAttachmentInfoByRoomId_withSizeRange() {
      UUID file1Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      OffsetDateTime ts = OffsetDateTime.now();
      AttachmentFilter attachFilter = AttachmentFilter.create().minSize(1000L).maxSize(5000L);
      when(fileMetadataRepository.getByRoomIdAndType(
              eq(roomId.toString()),
              eq(FileMetadataType.ATTACHMENT),
              eq(11),
              isNull(),
              any(AttachmentFilter.class)))
          .thenReturn(
              List.of(
                  FileMetadataBuilder.create()
                      .id(file1Id.toString())
                      .name("image.jpg")
                      .originalSize(2048L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(ts)
                      .updatedAt(ts)
                      .build()));

      AttachmentsPage result =
          attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, attachFilter, currentUser);

      assertEquals(1, result.attachments().size());
      assertEquals(2048L, result.attachments().get(0).getOriginalSize());
    }

    @Test
    @DisplayName("Returns attachments sorted by size descending and encodes size-based cursor")
    void getAttachmentInfoByRoomId_sortBySizeDescEncodesCursor() throws Exception {
      UUID file1Id = UUID.randomUUID();
      UUID file2Id = UUID.randomUUID();
      UUID file3Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      OffsetDateTime ts = OffsetDateTime.now();
      AttachmentFilter attachFilter = AttachmentFilter.create().sortBy("size").order("desc");
      when(fileMetadataRepository.getByRoomIdAndType(
              eq(roomId.toString()),
              eq(FileMetadataType.ATTACHMENT),
              eq(3),
              isNull(),
              any(AttachmentFilter.class)))
          .thenReturn(
              List.of(
                  FileMetadataBuilder.create()
                      .id(file1Id.toString())
                      .name("a.jpg")
                      .originalSize(3000L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(ts)
                      .updatedAt(ts)
                      .build(),
                  FileMetadataBuilder.create()
                      .id(file2Id.toString())
                      .name("b.jpg")
                      .originalSize(2000L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(ts)
                      .updatedAt(ts)
                      .build(),
                  FileMetadataBuilder.create()
                      .id(file3Id.toString())
                      .name("c.jpg")
                      .originalSize(1000L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(ts)
                      .updatedAt(ts)
                      .build()));

      AttachmentsPage result =
          attachmentService.getAttachmentInfoByRoomId(roomId, 2, null, attachFilter, currentUser);

      assertEquals(2, result.attachments().size());
      assertNotNull(result.cursor());
      String expectedCursor =
          Base64.getEncoder()
              .encodeToString(
                  objectMapper.writeValueAsBytes(
                      PaginationFilter.create(file2Id.toString(), null, 2000L, "size", "desc")));
      assertEquals(expectedCursor, result.cursor());
    }

    @Test
    @DisplayName("Returns empty list with no filter when no attachments match")
    void getAttachmentInfoByRoomId_withFilterNoResults() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      AttachmentFilter attachFilter = AttachmentFilter.create().mimeType("video/mp4");
      when(fileMetadataRepository.getByRoomIdAndType(
              eq(roomId.toString()),
              eq(FileMetadataType.ATTACHMENT),
              eq(11),
              isNull(),
              any(AttachmentFilter.class)))
          .thenReturn(List.of());

      AttachmentsPage result =
          attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, attachFilter, currentUser);

      assertEquals(0, result.attachments().size());
      assertNull(result.cursor());
    }

    @Test
    @DisplayName(
        "Throws BadRequestException when cursor sort params do not match current sort params")
    void getAttachmentInfoByRoomId_cursorSortMismatchThrowsBadRequest() throws Exception {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      UUID someId = UUID.randomUUID();
      String cursor =
          Base64.getEncoder()
              .encodeToString(
                  objectMapper.writeValueAsBytes(
                      PaginationFilter.create(someId.toString(), null, 2000L, "size", "desc")));
      AttachmentFilter attachFilter = AttachmentFilter.create().sortBy("created_at").order("desc");

      assertThrows(
          BadRequestException.class,
          () ->
              attachmentService.getAttachmentInfoByRoomId(
                  roomId, 10, cursor, attachFilter, currentUser));

      verifyNoInteractions(fileMetadataRepository);
    }

    @Test
    @DisplayName("Throws BadRequestException for a malformed pagination cursor")
    void getAttachmentInfoByRoomId_malformedCursorThrowsBadRequest() {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      String cursor = Base64.getEncoder().encodeToString("not-valid-json".getBytes());

      assertThrows(
          BadRequestException.class,
          () -> attachmentService.getAttachmentInfoByRoomId(roomId, 10, cursor, null, currentUser));

      verifyNoInteractions(fileMetadataRepository);
    }

    @Test
    @DisplayName("Accepts a legacy cursor without sort fields skipping sort mismatch validation")
    void getAttachmentInfoByRoomId_legacyCursorWithoutSortFieldsSkipsValidation() throws Exception {
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      UUID someId = UUID.randomUUID();
      OffsetDateTime ts = OffsetDateTime.now();
      String cursor =
          Base64.getEncoder()
              .encodeToString(
                  objectMapper.writeValueAsBytes(
                      PaginationFilter.create(someId.toString(), ts, null)));
      AttachmentFilter attachFilter = AttachmentFilter.create().sortBy("created_at").order("desc");
      when(fileMetadataRepository.getByRoomIdAndType(
              eq(roomId.toString()),
              eq(FileMetadataType.ATTACHMENT),
              eq(11),
              any(PaginationFilter.class),
              any(AttachmentFilter.class)))
          .thenReturn(List.of());

      AttachmentsPage result =
          attachmentService.getAttachmentInfoByRoomId(
              roomId, 10, cursor, attachFilter, currentUser);

      assertEquals(0, result.attachments().size());
      assertNull(result.cursor());
    }

    @Test
    @DisplayName("Encodes ascending size-based cursor with asc sort context")
    void getAttachmentInfoByRoomId_sortBySizeAscEncodesCursor() throws Exception {
      UUID file1Id = UUID.randomUUID();
      UUID file2Id = UUID.randomUUID();
      UUID file3Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      OffsetDateTime ts = OffsetDateTime.now();
      AttachmentFilter attachFilter = AttachmentFilter.create().sortBy("size").order("asc");
      when(fileMetadataRepository.getByRoomIdAndType(
              eq(roomId.toString()),
              eq(FileMetadataType.ATTACHMENT),
              eq(3),
              isNull(),
              any(AttachmentFilter.class)))
          .thenReturn(
              List.of(
                  FileMetadataBuilder.create()
                      .id(file1Id.toString())
                      .name("small.jpg")
                      .originalSize(500L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(ts)
                      .updatedAt(ts)
                      .build(),
                  FileMetadataBuilder.create()
                      .id(file2Id.toString())
                      .name("medium.jpg")
                      .originalSize(1000L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(ts)
                      .updatedAt(ts)
                      .build(),
                  FileMetadataBuilder.create()
                      .id(file3Id.toString())
                      .name("large.jpg")
                      .originalSize(2000L)
                      .mimeType("image/jpg")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(ts)
                      .updatedAt(ts)
                      .build()));

      AttachmentsPage result =
          attachmentService.getAttachmentInfoByRoomId(roomId, 2, null, attachFilter, currentUser);

      assertEquals(2, result.attachments().size());
      assertNotNull(result.cursor());
      String expectedCursor =
          Base64.getEncoder()
              .encodeToString(
                  objectMapper.writeValueAsBytes(
                      PaginationFilter.create(file2Id.toString(), null, 1000L, "size", "asc")));
      assertEquals(expectedCursor, result.cursor());
    }

    @Test
    @DisplayName("Returns attachments matching a MIME type prefix filter")
    void getAttachmentInfoByRoomId_withMimeTypePrefixFilter() {
      UUID file1Id = UUID.randomUUID();
      UserPrincipal currentUser = UserPrincipal.create(user1Id);
      OffsetDateTime ts = OffsetDateTime.now();
      AttachmentFilter attachFilter = AttachmentFilter.create().mimeType("image/");
      when(fileMetadataRepository.getByRoomIdAndType(
              eq(roomId.toString()),
              eq(FileMetadataType.ATTACHMENT),
              eq(11),
              isNull(),
              any(AttachmentFilter.class)))
          .thenReturn(
              List.of(
                  FileMetadataBuilder.create()
                      .id(file1Id.toString())
                      .name("photo.png")
                      .originalSize(1024L)
                      .mimeType("image/png")
                      .type(FileMetadataType.ATTACHMENT)
                      .userId(user1Id.toString())
                      .roomId(roomId.toString())
                      .createdAt(ts)
                      .updatedAt(ts)
                      .build()));

      AttachmentsPage result =
          attachmentService.getAttachmentInfoByRoomId(roomId, 10, null, attachFilter, currentUser);

      assertEquals(1, result.attachments().size());
      assertEquals("image/png", result.attachments().get(0).getMimeType());
      assertNull(result.cursor());
    }
  }

  @Nested
  @DisplayName("Copy video preview tests")
  class CopyVideoPreviewTests {

    private FileMetadata source(String mimeType) {
      return FileMetadata.create()
          .id(UUID.randomUUID().toString())
          .name("clip")
          .originalSize(1024L)
          .mimeType(mimeType)
          .type(FileMetadataType.ATTACHMENT)
          .userId(UUID.randomUUID().toString())
          .roomId(UUID.randomUUID().toString());
    }

    @Test
    @DisplayName("Copies the preview frame of a video from its uploader to the copy's owner")
    void copyVideoPreview_video_copiesPreviewAsync() {
      FileMetadata source = source("video/mp4");

      attachmentService.copyVideoPreview(source, "copy-id", "copy-owner");

      ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
      verify(previewClient, timeout(1000))
          .copyVideoPreview(query.capture(), eq("copy-id"), eq("copy-owner"));
      assertEquals(source.getId(), query.getValue().getFileId());
      assertEquals(source.getUserId(), query.getValue().getOwnerId());
    }

    @Test
    @DisplayName("Does nothing for an attachment that is not a video")
    void copyVideoPreview_notVideo_noCopy() {
      attachmentService.copyVideoPreview(source("image/png"), "copy-id", "copy-owner");

      verify(previewClient, after(300).never()).copyVideoPreview(any(), any(), any());
    }

    @Test
    @DisplayName("A preview service failure is swallowed")
    void copyVideoPreview_previewFailure_swallowed() {
      doThrow(new RuntimeException("previewer unreachable"))
          .when(previewClient)
          .copyVideoPreview(any(), any(), any());

      assertDoesNotThrow(
          () -> attachmentService.copyVideoPreview(source("video/mp4"), "copy-id", "copy-owner"));
      verify(previewClient, timeout(1000)).copyVideoPreview(any(), any(), any());
    }
  }
}
