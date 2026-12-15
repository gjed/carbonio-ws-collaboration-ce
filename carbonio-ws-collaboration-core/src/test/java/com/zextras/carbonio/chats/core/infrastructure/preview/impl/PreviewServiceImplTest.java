// SPDX-FileCopyrightText: 2023 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.chats.core.infrastructure.preview.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.chats.core.annotations.UnitTest;
import com.zextras.carbonio.chats.core.config.AppConfig;
import com.zextras.carbonio.chats.core.config.ConfigName;
import com.zextras.carbonio.chats.core.data.entity.FileMetadata;
import com.zextras.carbonio.chats.core.data.entity.FileMetadataBuilder;
import com.zextras.carbonio.chats.core.data.entity.Room;
import com.zextras.carbonio.chats.core.data.entity.Subscription;
import com.zextras.carbonio.chats.core.data.model.FileResponse;
import com.zextras.carbonio.chats.core.data.type.FileMetadataType;
import com.zextras.carbonio.chats.core.data.type.RoomType;
import com.zextras.carbonio.chats.core.exception.ForbiddenException;
import com.zextras.carbonio.chats.core.exception.PreviewException;
import com.zextras.carbonio.chats.core.exception.VideoPreviewFailedException;
import com.zextras.carbonio.chats.core.exception.VideoPreviewGeneratingException;
import com.zextras.carbonio.chats.core.exception.VideoPreviewTooLargeException;
import com.zextras.carbonio.chats.core.exception.VideoPreviewUnsupportedException;
import com.zextras.carbonio.chats.core.infrastructure.preview.PreviewService;
import com.zextras.carbonio.chats.core.repository.FileMetadataRepository;
import com.zextras.carbonio.chats.core.service.RoomAccess;
import com.zextras.carbonio.chats.core.service.impl.AttachmentAccessValidator;
import com.zextras.carbonio.chats.core.web.security.UserPrincipal;
import com.zextras.carbonio.chats.model.ImageQualityEnumDto;
import com.zextras.carbonio.chats.model.ImageShapeEnumDto;
import com.zextras.carbonio.chats.model.ImageTypeEnumDto;
import com.zextras.carbonio.preview.sdk.PreviewClient;
import com.zextras.carbonio.preview.sdk.PreviewResponse;
import com.zextras.carbonio.preview.sdk.Query;
import io.vavr.control.Option;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@UnitTest
class PreviewServiceImplTest {

  private final RoomAccess roomAccess;
  private final FileMetadataRepository fileMetadataRepository;
  private final PreviewClient previewClient;
  private final AppConfig appConfig;
  private final PreviewService previewService;
  private static Room room1;
  private static UUID user1Id;
  private static UUID user2Id;

  public PreviewServiceImplTest() {
    this.fileMetadataRepository = mock(FileMetadataRepository.class);
    this.previewClient = mock(PreviewClient.class);
    this.appConfig = mock(AppConfig.class);
    // Default to a very large max size so the literal size-gate doesn't interfere with tests
    // that don't care about it. Individual tests override as needed.
    when(this.appConfig.get(Long.class, ConfigName.MAX_VIDEO_SIZE_PREVIEW_IN_MB))
        .thenReturn(Optional.of(100_000L));
    this.roomAccess = mock(RoomAccess.class);
    this.previewService =
        new PreviewServiceImpl(
            new AttachmentAccessValidator(roomAccess),
            fileMetadataRepository,
            previewClient,
            appConfig);
  }

  @BeforeAll
  public static void setup() {
    user1Id = UUID.randomUUID();
    user2Id = UUID.randomUUID();
    room1 = Room.create();
    room1
        .id(UUID.randomUUID().toString())
        .type(RoomType.GROUP)
        .name("room1")
        .description("Room one")
        .subscriptions(
            List.of(
                Subscription.create(room1, user1Id.toString()).owner(true),
                Subscription.create(room1, user2Id.toString()).owner(false)));
  }

  @Test
  @DisplayName("Returns the preview of an image")
  void getImagePreview() throws IOException {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("snoopy.jpg")
            .mimeType("image/jpeg")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    PreviewResponse mockPreviewResponse =
        new PreviewResponse(new ByteArrayInputStream("image".getBytes()), 5L, "image/jpeg");
    ArgumentCaptor<Query> parametersCapture = ArgumentCaptor.forClass(Query.class);
    when(previewClient.getPreviewOfImage(any(Query.class))).thenReturn(mockPreviewResponse);
    FileResponse previewImageResponse =
        previewService.getImage(
            currentUser,
            fileId,
            "100x100",
            Option.of(ImageQualityEnumDto.HIGH),
            Option.of(ImageTypeEnumDto.JPEG),
            Option.of(false));

    verify(previewClient, times(1)).getPreviewOfImage(parametersCapture.capture());
    Query captured = parametersCapture.getValue();
    assertEquals(user1Id.toString(), captured.getOwnerId());
    assertEquals("chats", captured.getServiceType());
    assertEquals(fileId.toString(), captured.getFileId());
    assertEquals(0, captured.getVersion());
    assertEquals("100x100", captured.getArea());
    assertEquals("high", captured.getQuality());
    assertEquals("jpeg", captured.getOutputFormat());
    assertEquals(false, captured.isCrop());
    assertEquals("image", new String(previewImageResponse.getContent().readAllBytes()));
    assertEquals(5, previewImageResponse.getLength());
    assertEquals("image/jpeg", previewImageResponse.getMimeType());
  }

  @Test
  @DisplayName("Returns the thumbnail of an image")
  void getImageThumbnail() throws IOException {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("snoopy.jpg")
            .mimeType("image/jpeg")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    PreviewResponse mockPreviewResponse =
        new PreviewResponse(new ByteArrayInputStream("image".getBytes()), 5L, "image/jpeg");
    ArgumentCaptor<Query> parametersCapture = ArgumentCaptor.forClass(Query.class);
    when(previewClient.getThumbnailOfImage(any(Query.class))).thenReturn(mockPreviewResponse);
    FileResponse previewImageResponse =
        previewService.getImageThumbnail(
            currentUser,
            fileId,
            "100x100",
            Option.of(ImageQualityEnumDto.HIGH),
            Option.of(ImageTypeEnumDto.JPEG),
            Option.of(ImageShapeEnumDto.RECTANGULAR));

    verify(previewClient, times(1)).getThumbnailOfImage(parametersCapture.capture());
    Query captured = parametersCapture.getValue();
    assertEquals(user1Id.toString(), captured.getOwnerId());
    assertEquals("chats", captured.getServiceType());
    assertEquals(fileId.toString(), captured.getFileId());
    assertEquals(0, captured.getVersion());
    assertEquals("100x100", captured.getArea());
    assertEquals("high", captured.getQuality());
    assertEquals("jpeg", captured.getOutputFormat());
    assertEquals("rectangular", captured.getShape());
    assertEquals("image", new String(previewImageResponse.getContent().readAllBytes()));
    assertEquals(5, previewImageResponse.getLength());
    assertEquals("image/jpeg", previewImageResponse.getMimeType());
  }

  @Test
  @DisplayName("Returns the preview of a pdf")
  void getPDFPreview() throws IOException {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("test.pdf")
            .mimeType("application/pdf")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    PreviewResponse mockPreviewResponse =
        new PreviewResponse(new ByteArrayInputStream("pdf".getBytes()), 3L, "application/pdf");
    ArgumentCaptor<Query> parametersCapture = ArgumentCaptor.forClass(Query.class);
    when(previewClient.getPreviewOfPdf(any(Query.class))).thenReturn(mockPreviewResponse);
    FileResponse previewImageResponse = previewService.getPDF(currentUser, fileId, 1, 0);

    verify(previewClient, times(1)).getPreviewOfPdf(parametersCapture.capture());
    Query captured = parametersCapture.getValue();
    assertEquals(user1Id.toString(), captured.getOwnerId());
    assertEquals("chats", captured.getServiceType());
    assertEquals(fileId.toString(), captured.getFileId());
    assertEquals(0, captured.getVersion());
    assertEquals(1, captured.getFirstPage());
    assertEquals(0, captured.getLastPage());
    assertEquals("pdf", new String(previewImageResponse.getContent().readAllBytes()));
    assertEquals(3, previewImageResponse.getLength());
    assertEquals("application/pdf", previewImageResponse.getMimeType());
  }

  @Test
  @DisplayName("Returns the thumbnail of a pdf")
  void getPDFThumbnail() throws IOException {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("test.pdf")
            .mimeType("application/pdf")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    PreviewResponse mockPreviewResponse =
        new PreviewResponse(new ByteArrayInputStream("pdf".getBytes()), 3L, "application/pdf");
    ArgumentCaptor<Query> parametersCapture = ArgumentCaptor.forClass(Query.class);
    when(previewClient.getThumbnailOfPdf(any(Query.class))).thenReturn(mockPreviewResponse);
    FileResponse previewImageResponse =
        previewService.getPDFThumbnail(
            currentUser,
            fileId,
            "100x100",
            Option.of(ImageQualityEnumDto.HIGH),
            Option.of(ImageTypeEnumDto.JPEG),
            Option.of(ImageShapeEnumDto.RECTANGULAR));

    verify(previewClient, times(1)).getThumbnailOfPdf(parametersCapture.capture());
    Query captured = parametersCapture.getValue();
    assertEquals(user1Id.toString(), captured.getOwnerId());
    assertEquals("chats", captured.getServiceType());
    assertEquals(fileId.toString(), captured.getFileId());
    assertEquals(0, captured.getVersion());
    assertEquals("100x100", captured.getArea());
    assertEquals("high", captured.getQuality());
    assertEquals("jpeg", captured.getOutputFormat());
    assertEquals("rectangular", captured.getShape());
    assertEquals("pdf", new String(previewImageResponse.getContent().readAllBytes()));
    assertEquals(3, previewImageResponse.getLength());
    assertEquals("application/pdf", previewImageResponse.getMimeType());
  }

  @Test
  @DisplayName("Proxies video preview request to preview service and returns frame bytes")
  void getVideoPreview_proxiesToPreviewService() throws IOException {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("clip.mp4")
            .mimeType("video/mp4")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .originalSize(1024L)
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    PreviewResponse mockPreviewResponse =
        new PreviewResponse(new ByteArrayInputStream("frame".getBytes()), 5L, "image/jpeg");
    ArgumentCaptor<Query> parametersCapture = ArgumentCaptor.forClass(Query.class);
    when(previewClient.getPreviewOfVideo(any(Query.class))).thenReturn(mockPreviewResponse);

    FileResponse previewResponse =
        previewService.getVideo(
            currentUser,
            fileId,
            "100x100",
            Option.of(ImageQualityEnumDto.HIGH),
            Option.of(ImageTypeEnumDto.JPEG),
            Option.of(false));

    verify(previewClient, times(1)).getPreviewOfVideo(parametersCapture.capture());
    Query captured = parametersCapture.getValue();
    assertEquals(fileId.toString(), captured.getFileId()); // the video file id itself
    assertEquals("100x100", captured.getArea());
    assertEquals("high", captured.getQuality());
    assertEquals("jpeg", captured.getOutputFormat());
    assertEquals(false, captured.isCrop());
    assertEquals("frame", new String(previewResponse.getContent().readAllBytes()));
    assertEquals(5, previewResponse.getLength());
    assertEquals("image/jpeg", previewResponse.getMimeType());
  }

  @Test
  @DisplayName("When preview returns 202 (generating), throws VideoPreviewGeneratingException")
  void getVideoPreview_when202_throwsVideoPreviewGeneratingException() {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("clip.mp4")
            .mimeType("video/mp4")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .originalSize(1024L)
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    when(previewClient.getPreviewOfVideo(any(Query.class)))
        .thenThrow(new com.zextras.carbonio.preview.sdk.PreviewException(202, "Accepted"));

    assertThrows(
        VideoPreviewGeneratingException.class,
        () ->
            previewService.getVideo(
                currentUser,
                fileId,
                "100x100",
                Option.of(ImageQualityEnumDto.HIGH),
                Option.of(ImageTypeEnumDto.JPEG),
                Option.of(false)));
  }

  @Test
  @DisplayName("When preview returns 415 (unsupported), throws VideoPreviewUnsupportedException")
  void getVideoPreview_when415_throwsVideoPreviewUnsupportedException() {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("clip.mp4")
            .mimeType("video/mp4")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .originalSize(1024L)
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    when(previewClient.getPreviewOfVideo(any(Query.class)))
        .thenThrow(
            new com.zextras.carbonio.preview.sdk.PreviewException(415, "Unsupported Media Type"));

    assertThrows(
        VideoPreviewUnsupportedException.class,
        () ->
            previewService.getVideo(
                currentUser,
                fileId,
                "100x100",
                Option.of(ImageQualityEnumDto.HIGH),
                Option.of(ImageTypeEnumDto.JPEG),
                Option.of(false)));
  }

  @Test
  @DisplayName("When preview returns 422 (failed), throws VideoPreviewFailedException")
  void getVideoPreview_when422_throwsVideoPreviewFailedException() {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("clip.mp4")
            .mimeType("video/mp4")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .originalSize(1024L)
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    when(previewClient.getPreviewOfVideo(any(Query.class)))
        .thenThrow(
            new com.zextras.carbonio.preview.sdk.PreviewException(422, "Unprocessable Content"));

    assertThrows(
        VideoPreviewFailedException.class,
        () ->
            previewService.getVideo(
                currentUser,
                fileId,
                "100x100",
                Option.of(ImageQualityEnumDto.HIGH),
                Option.of(ImageTypeEnumDto.JPEG),
                Option.of(false)));
  }

  @Test
  @DisplayName("When preview returns 424 (previewer DB dependency down), throws PreviewException")
  void getVideoPreview_when424_throwsPreviewException() {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("clip.mp4")
            .mimeType("video/mp4")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .originalSize(1024L)
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    when(previewClient.getPreviewOfVideo(any(Query.class)))
        .thenThrow(new com.zextras.carbonio.preview.sdk.PreviewException(424, "Failed Dependency"));

    assertThrows(
        PreviewException.class,
        () ->
            previewService.getVideo(
                currentUser,
                fileId,
                "100x100",
                Option.of(ImageQualityEnumDto.HIGH),
                Option.of(ImageTypeEnumDto.JPEG),
                Option.of(false)));
  }

  @Test
  @DisplayName("Thumbnail: proxies video thumbnail request to preview service")
  void getVideoThumbnail_proxiesToPreviewService() throws IOException {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("clip.mp4")
            .mimeType("video/mp4")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .originalSize(1024L)
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    PreviewResponse mockPreviewResponse =
        new PreviewResponse(new ByteArrayInputStream("frame".getBytes()), 5L, "image/jpeg");
    ArgumentCaptor<Query> parametersCapture = ArgumentCaptor.forClass(Query.class);
    when(previewClient.getThumbnailOfVideo(any(Query.class))).thenReturn(mockPreviewResponse);

    FileResponse previewResponse =
        previewService.getVideoThumbnail(
            currentUser,
            fileId,
            "100x100",
            Option.of(ImageQualityEnumDto.HIGH),
            Option.of(ImageTypeEnumDto.JPEG),
            Option.of(ImageShapeEnumDto.RECTANGULAR));

    verify(previewClient, times(1)).getThumbnailOfVideo(parametersCapture.capture());
    Query captured = parametersCapture.getValue();
    assertEquals(fileId.toString(), captured.getFileId());
    assertEquals("100x100", captured.getArea());
    assertEquals("high", captured.getQuality());
    assertEquals("jpeg", captured.getOutputFormat());
    assertEquals("rectangular", captured.getShape());
    assertEquals("frame", new String(previewResponse.getContent().readAllBytes()));
    assertEquals(5, previewResponse.getLength());
    assertEquals("image/jpeg", previewResponse.getMimeType());
  }

  @Test
  @DisplayName("Size gate: maxMb=0 is a literal 0 (rejects every video), not unlimited")
  void getVideoPreview_whenMaxSizeZero_throwsTooLarge() {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("clip.mp4")
            .mimeType("video/mp4")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .originalSize(1024L)
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    when(appConfig.get(Long.class, ConfigName.MAX_VIDEO_SIZE_PREVIEW_IN_MB))
        .thenReturn(Optional.of(0L));

    assertThrows(
        VideoPreviewTooLargeException.class,
        () ->
            previewService.getVideo(
                currentUser,
                fileId,
                "100x100",
                Option.of(ImageQualityEnumDto.HIGH),
                Option.of(ImageTypeEnumDto.JPEG),
                Option.of(false)));
    verify(previewClient, times(0)).getPreviewOfVideo(any(Query.class));
  }

  @Test
  @DisplayName("Returns error if user is not in the room")
  void getImagePreviewNotAuthorized() {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("snoopy.jpg")
            .mimeType("image/jpeg")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    doThrow(new ForbiddenException())
        .when(roomAccess)
        .requireMember(UUID.fromString(room1.getId()), currentUser);

    assertThrows(
        ForbiddenException.class,
        () ->
            previewService.getImage(
                currentUser,
                fileId,
                "100x100",
                Option.of(ImageQualityEnumDto.HIGH),
                Option.of(ImageTypeEnumDto.JPEG),
                Option.of(false)));
  }

  @Test
  @DisplayName("Returns error if preview returns an error")
  void getImagePreviewPreviewException() {
    UUID fileId = UUID.randomUUID();
    UserPrincipal currentUser = UserPrincipal.create(user1Id);
    FileMetadata expectedMetadata =
        FileMetadataBuilder.create()
            .id(fileId.toString())
            .name("snoopy.jpg")
            .mimeType("image/jpeg")
            .type(FileMetadataType.ATTACHMENT)
            .userId(user1Id.toString())
            .roomId(room1.getId())
            .build();
    when(fileMetadataRepository.getById(fileId.toString()))
        .thenReturn(Optional.of(expectedMetadata));
    when(previewClient.getPreviewOfImage(any(Query.class)))
        .thenThrow(new com.zextras.carbonio.preview.sdk.PreviewException(500, "server error"));
    assertThrows(
        PreviewException.class,
        () ->
            previewService.getImage(
                currentUser,
                fileId,
                "100x100",
                Option.of(ImageQualityEnumDto.HIGH),
                Option.of(ImageTypeEnumDto.JPEG),
                Option.of(false)));
  }
}
