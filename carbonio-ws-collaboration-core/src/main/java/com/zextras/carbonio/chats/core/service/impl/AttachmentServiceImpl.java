// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.service.impl;

import static org.apache.commons.lang3.math.NumberUtils.min;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.zextras.carbonio.chats.core.data.entity.FileMetadata;
import com.zextras.carbonio.chats.core.data.entity.Message;
import com.zextras.carbonio.chats.core.data.model.AttachmentFilter;
import com.zextras.carbonio.chats.core.data.model.AttachmentsPage;
import com.zextras.carbonio.chats.core.data.model.BulkDeleteResult;
import com.zextras.carbonio.chats.core.data.model.FileContentAndMetadata;
import com.zextras.carbonio.chats.core.data.model.PaginationFilter;
import com.zextras.carbonio.chats.core.data.type.FileMetadataType;
import com.zextras.carbonio.chats.core.exception.BadRequestException;
import com.zextras.carbonio.chats.core.exception.ForbiddenException;
import com.zextras.carbonio.chats.core.exception.InternalErrorException;
import com.zextras.carbonio.chats.core.exception.NotFoundException;
import com.zextras.carbonio.chats.core.exception.StorageException;
import com.zextras.carbonio.chats.core.infrastructure.event.mapper.TimelineItemMapper;
import com.zextras.carbonio.chats.core.infrastructure.messaging.MessageReceivedBroadcaster;
import com.zextras.carbonio.chats.core.infrastructure.storage.StoragesService;
import com.zextras.carbonio.chats.core.logging.ChatsLogger;
import com.zextras.carbonio.chats.core.metrics.ChatsMetrics;
import com.zextras.carbonio.chats.core.repository.FileMetadataRepository;
import com.zextras.carbonio.chats.core.repository.MessageRepository;
import com.zextras.carbonio.chats.core.repository.MessageWriteRepository;
import com.zextras.carbonio.chats.core.service.AttachmentService;
import com.zextras.carbonio.chats.core.service.RoomAccess;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.TimelineMessageDto;
import com.zextras.carbonio.preview.sdk.PreviewClient;
import com.zextras.carbonio.preview.sdk.QueryBuilder;
import jakarta.annotation.Nullable;
import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

@Singleton
public class AttachmentServiceImpl implements AttachmentService {

  private static final String VIDEO_MIME_PREFIX = "video/";
  private static final String SERVICE_TYPE_CHATS = "chats";

  private final FileMetadataRepository fileMetadataRepository;
  private final StoragesService storagesService;
  private final RoomAccess roomAccess;
  private final AttachmentAccessValidator attachmentAccessValidator;
  private final MessageWriteRepository messageWriteRepository;
  private final MessageRepository messageRepository;
  private final MessageReceivedBroadcaster messageReceivedBroadcaster;
  private final TimelineItemMapper timelineItemMapper;
  private final ObjectMapper objectMapper;
  private final PreviewClient previewClient;
  private final ChatsMetrics chatsMetrics;

  @Inject
  public AttachmentServiceImpl(
      FileMetadataRepository fileMetadataRepository,
      StoragesService storagesService,
      RoomAccess roomAccess,
      MessageWriteRepository messageWriteRepository,
      MessageRepository messageRepository,
      MessageReceivedBroadcaster messageReceivedBroadcaster,
      TimelineItemMapper timelineItemMapper,
      ObjectMapper objectMapper,
      PreviewClient previewClient,
      AttachmentAccessValidator attachmentAccessValidator,
      ChatsMetrics chatsMetrics) {
    this.fileMetadataRepository = fileMetadataRepository;
    this.storagesService = storagesService;
    this.roomAccess = roomAccess;
    this.messageWriteRepository = messageWriteRepository;
    this.messageRepository = messageRepository;
    this.messageReceivedBroadcaster = messageReceivedBroadcaster;
    this.timelineItemMapper = timelineItemMapper;
    this.objectMapper = objectMapper;
    this.previewClient = previewClient;
    this.attachmentAccessValidator = attachmentAccessValidator;
    this.chatsMetrics = chatsMetrics;
  }

  @Override
  public FileContentAndMetadata getAttachmentById(UUID fileId, UserPrincipal currentUser) {
    FileMetadata metadata =
        fileMetadataRepository
            .getById(fileId.toString())
            .orElseThrow(
                () -> new NotFoundException(String.format("Attachment '%s' not found", fileId)));
    attachmentAccessValidator.validate(metadata, currentUser);
    boolean isAttachment = FileMetadataType.ATTACHMENT.equals(metadata.getType());
    return new FileContentAndMetadata(
        storagesService.getFileStreamById(metadata.getId(), metadata.getUserId()),
        metadata,
        () -> {
          if (isAttachment) {
            chatsMetrics.attachmentDownloaded();
          }
        });
  }

  @Override
  public AttachmentsPage getAttachmentInfoByRoomId(
      UUID roomId,
      Integer limit,
      @Nullable String cursor,
      @Nullable AttachmentFilter attachmentFilter,
      UserPrincipal currentUser) {
    roomAccess.requireMember(roomId, currentUser);
    PaginationFilter paginationFilter = null;
    if (cursor != null) {
      try {
        paginationFilter =
            objectMapper.readValue(Base64.getDecoder().decode(cursor), PaginationFilter.class);
      } catch (IOException e) {
        throw new BadRequestException("Cannot parse pagination cursor", e);
      }
      if (paginationFilter.getSortBy() != null && paginationFilter.getOrder() != null) {
        String currentSortBy =
            attachmentFilter != null ? attachmentFilter.getSortBy() : "created_at";
        String currentOrder = attachmentFilter != null ? attachmentFilter.getOrder() : "desc";
        if (!paginationFilter.getSortBy().equals(currentSortBy)
            || !paginationFilter.getOrder().equals(currentOrder)) {
          throw new BadRequestException(
              "Pagination cursor sort parameters do not match current query sort parameters");
        }
      }
    }
    List<FileMetadata> metadataList =
        fileMetadataRepository.getByRoomIdAndType(
            roomId.toString(),
            FileMetadataType.ATTACHMENT,
            limit + 1,
            paginationFilter,
            attachmentFilter);
    long total =
        fileMetadataRepository.countByRoomIdAndType(
            roomId.toString(), FileMetadataType.ATTACHMENT, attachmentFilter);
    return new AttachmentsPage(
        total,
        metadataList.subList(0, min(limit, metadataList.size())),
        createNextCursor(metadataList, limit, attachmentFilter).orElse(null));
  }

  private Optional<String> createNextCursor(
      List<FileMetadata> list, int limit, @Nullable AttachmentFilter attachmentFilter) {
    if (list.size() > limit) {
      try {
        FileMetadata last = list.get(limit - 1);
        boolean sortByCreatedAt = attachmentFilter == null || attachmentFilter.isSortByCreatedAt();
        String sortBy = attachmentFilter != null ? attachmentFilter.getSortBy() : "created_at";
        String order = attachmentFilter != null ? attachmentFilter.getOrder() : "desc";
        PaginationFilter nextFilter =
            sortByCreatedAt
                ? PaginationFilter.create(last.getId(), last.getCreatedAt(), null, sortBy, order)
                : PaginationFilter.create(
                    last.getId(), null, last.getOriginalSize(), sortBy, order);
        return Optional.of(
            Base64.getEncoder().encodeToString(objectMapper.writeValueAsBytes(nextFilter)));
      } catch (JsonProcessingException e) {
        throw new InternalErrorException("Cannot generate next pagination cursor");
      }
    }
    return Optional.empty();
  }

  @Override
  public List<FileMetadata> getAttachmentsInfoByIds(List<String> fileIds) {
    return fileMetadataRepository.getByIds(fileIds);
  }

  @Override
  public FileMetadata getAttachmentInfoById(UUID fileId, UserPrincipal currentUser) {
    FileMetadata metadata =
        fileMetadataRepository
            .getById(fileId.toString())
            .orElseThrow(
                () -> new NotFoundException(String.format("Attachment '%s' not found", fileId)));
    attachmentAccessValidator.validate(metadata, currentUser);
    return metadata;
  }

  @Override
  public Message addAttachment(
      UUID roomId,
      InputStream file,
      String mimeType,
      Long contentLength,
      String fileName,
      String description,
      @Nullable String replyId,
      @Nullable String area,
      @Nullable String tempId,
      String messageId,
      UserPrincipal currentUser) {
    UUID fileId = UUID.randomUUID();
    storagesService.saveFile(file, fileId.toString(), currentUser.getId(), contentLength);
    Message message;
    try {
      message =
          sendAttachment(
              roomId.toString(),
              currentUser.getId(),
              fileId.toString(),
              fileName,
              mimeType,
              contentLength,
              description,
              replyId,
              area,
              tempId,
              messageId);
    } catch (RuntimeException e) {
      try {
        storagesService.deleteFile(fileId.toString(), currentUser.getId());
      } catch (Exception cleanup) {
        ChatsLogger.warn("Failed to delete orphan attachment blob: " + cleanup.getMessage());
      }
      throw e;
    }
    return message;
  }

  @Override
  public void deleteAttachment(UUID fileId, UserPrincipal currentUser) {
    FileMetadata metadata =
        fileMetadataRepository
            .getById(fileId.toString())
            .orElseThrow(
                () -> new NotFoundException(String.format("Attachment '%s' not found", fileId)));
    roomAccess.requireMember(UUID.fromString(metadata.getRoomId()), currentUser);
    if (!currentUser.getId().equals(metadata.getUserId())) {
      throw new ForbiddenException(
          String.format("User '%s' can not delete attachment '%s'", currentUser.getId(), fileId));
    }
    storagesService.deleteFile(fileId.toString(), metadata.getUserId());
    fileMetadataRepository.delete(metadata);
    // Fire-and-forget: delete the video preview in the preview service. Orphaned previews are
    // acceptable (Q: orphan preview is acceptable per spec); never fail WSC delete because of this.
    if (metadata.getMimeType() != null && metadata.getMimeType().startsWith(VIDEO_MIME_PREFIX)) {
      deleteVideoPreviewSilently(fileId.toString(), metadata.getUserId());
    }
  }

  @Override
  public void deleteAttachmentsByIds(List<String> allIds, UserPrincipal currentUser) {
    try {
      List<String> failedIds = storagesService.deleteFileList(allIds, currentUser.getId());
      if (!failedIds.isEmpty()) {
        ChatsLogger.warn(
            "Failed to delete " + failedIds.size() + " attachment(s) from storage: " + failedIds);
      }
      List<String> successIds = allIds.stream().filter(id -> !failedIds.contains(id)).toList();
      fileMetadataRepository.deleteByIds(successIds);
      // Fire-and-forget: delete video previews for successfully deleted attachments.
      // We do not have the mime types at this point, so we attempt delete for all ids and let
      // preview return 404 for non-video ones (the call is idempotent from WSC's perspective).
      for (String id : successIds) {
        deleteVideoPreviewSilently(id, currentUser.getId());
      }
    } catch (StorageException e) {
      ChatsLogger.warn("Error while deleting attachments " + allIds, e);
    }
  }

  @Override
  public void deleteAttachmentFiles(List<String> fileIds, UserPrincipal currentUser) {
    if (fileIds.isEmpty()) {
      return;
    }
    try {
      List<String> failedIds = storagesService.deleteFileList(fileIds, currentUser.getId());
      if (!failedIds.isEmpty()) {
        ChatsLogger.warn(
            "Failed to delete "
                + failedIds.size()
                + " attachment file(s) from storage: "
                + failedIds);
      }
      fileIds.stream()
          .filter(id -> !failedIds.contains(id))
          .forEach(id -> deleteVideoPreviewSilently(id, currentUser.getId()));
    } catch (Exception e) {
      ChatsLogger.warn("Error while deleting attachment files " + fileIds, e);
    }
  }

  @Override
  public BulkDeleteResult bulkDeleteRoomAttachments(
      UUID roomId, List<UUID> fileIds, UserPrincipal currentUser) {
    roomAccess.requireMember(roomId, currentUser);
    List<String> fileIdStrings = fileIds.stream().map(UUID::toString).collect(Collectors.toList());
    List<String> accessibleIds =
        fileMetadataRepository.getIdsByIdsAndRoomIdAndUserId(
            fileIdStrings, roomId.toString(), currentUser.getId());
    if (accessibleIds.size() != fileIdStrings.size()) {
      throw new ForbiddenException("One or more attachments were not found or are not accessible");
    }
    List<String> failedIds = storagesService.deleteFileList(fileIdStrings, currentUser.getId());
    if (!failedIds.isEmpty()) {
      ChatsLogger.warn(
          "Failed to delete "
              + failedIds.size()
              + " attachment(s) from storage in room "
              + roomId
              + ": "
              + failedIds);
    }
    List<String> successIds =
        fileIdStrings.stream().filter(id -> !failedIds.contains(id)).collect(Collectors.toList());
    fileMetadataRepository.deleteByIds(successIds);
    // Fire-and-forget: delete video previews for successfully deleted attachments. Owner id is
    // the current user (all are owned by them per the accessibleIds check above).
    for (String id : successIds) {
      deleteVideoPreviewSilently(id, currentUser.getId());
    }
    return new BulkDeleteResult(
        successIds.stream().map(UUID::fromString).toList(),
        failedIds.stream().map(UUID::fromString).toList());
  }

  @Override
  public void copyVideoPreview(FileMetadata source, String copyId, String copyOwnerId) {
    if (source.getMimeType() == null || !source.getMimeType().startsWith(VIDEO_MIME_PREFIX)) {
      return;
    }
    CompletableFuture.runAsync(
        () -> {
          try {
            previewClient.copyVideoPreview(
                new QueryBuilder()
                    .fileId(source.getId())
                    .version(0)
                    .serviceType(SERVICE_TYPE_CHATS)
                    .ownerId(source.getUserId())
                    .build(),
                copyId,
                copyOwnerId);
          } catch (Exception e) {
            ChatsLogger.warn(
                "Failed to copy video preview for attachment "
                    + source.getId()
                    + " → "
                    + copyId
                    + ": "
                    + e.getMessage());
          }
        });
  }

  private Message sendAttachment(
      String roomId,
      String senderId,
      String fileId,
      String fileName,
      String mimeType,
      long originalSize,
      String description,
      @Nullable String replyId,
      @Nullable String area,
      @Nullable String tempId,
      String messageId) {
    String text = description != null ? description : "";

    FileMetadata metadata =
        FileMetadata.create()
            .id(fileId)
            .name(fileName)
            .originalSize(originalSize)
            .mimeType(mimeType)
            .type(FileMetadataType.ATTACHMENT)
            .userId(senderId)
            .roomId(roomId)
            .messageId(messageId)
            .area(area);
    fileMetadataRepository.save(metadata);
    MessageWriteRepository.SendResult sent;
    try {
      sent = messageWriteRepository.sendMessage(roomId, senderId, text, messageId, replyId, fileId);
      if (sent.status() != MessageWriteRepository.SendStatus.SENT) {
        throw rejectedAttachmentMessage(sent.status(), roomId, senderId, replyId);
      }
    } catch (RuntimeException e) {
      fileMetadataRepository.delete(metadata);
      throw e;
    }
    Message message =
        Message.create()
            .id(messageId)
            .roomId(roomId)
            .senderId(senderId)
            .text(text)
            .replyToId(replyId)
            .attachmentId(fileId)
            .createdAt(sent.createdAt());

    try {
      Map<String, FileMetadata> attachmentsById = new HashMap<>();
      attachmentsById.put(fileId, metadata);
      TimelineMessageDto messageDto =
          timelineItemMapper.baseMessageFields(message, attachmentsById);
      if (replyId != null) {
        messageRepository
            .getById(replyId)
            .ifPresent(
                replied -> {
                  if (replied.getAttachmentId() != null) {
                    fileMetadataRepository
                        .getById(replied.getAttachmentId())
                        .ifPresent(meta -> attachmentsById.put(meta.getId(), meta));
                  }
                  messageDto.repliedMessage(
                      timelineItemMapper.baseMessageFields(replied, attachmentsById));
                });
      }
      messageReceivedBroadcaster.broadcast(roomId, messageDto, tempId);
    } catch (Exception e) {
      ChatsLogger.warn("Error broadcasting attachment message: " + e.getMessage());
    }
    return message;
  }

  private static RuntimeException rejectedAttachmentMessage(
      MessageWriteRepository.SendStatus status, String roomId, String senderId, String replyId) {
    return status == MessageWriteRepository.SendStatus.REPLY_NOT_FOUND
        ? new NotFoundException(String.format("Reply target '%s' not found", replyId))
        : new ForbiddenException(
            String.format("User '%s' is not a member of room '%s'", senderId, roomId));
  }

  /**
   * Calls {@link PreviewClient#deleteVideoPreview} off the request thread and swallows any
   * exception. Used in delete paths where preview cleanup must never fail or stall the WSC request.
   * A 404 from preview (no preview exists) is treated as a no-op; any other error is logged at WARN
   * level.
   */
  private void deleteVideoPreviewSilently(String fileId, String ownerId) {
    CompletableFuture.runAsync(
        () -> {
          try {
            previewClient.deleteVideoPreview(
                new QueryBuilder()
                    .fileId(fileId)
                    .version(0)
                    .serviceType(SERVICE_TYPE_CHATS)
                    .ownerId(ownerId)
                    .build());
          } catch (Exception e) {
            ChatsLogger.warn(
                "Failed to delete video preview for attachment " + fileId + ": " + e.getMessage());
          }
        });
  }
}
