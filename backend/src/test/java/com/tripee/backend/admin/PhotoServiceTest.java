package com.tripee.backend.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository;
import com.tripee.backend.service.admin.EditLockService;
import com.tripee.backend.service.admin.PhotoService;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@Tag("service")
class PhotoServiceTest {
  @TempDir Path storage;
  private final PhotoRightsRepository repository = mock(PhotoRightsRepository.class);
  private final EditLockService locks = mock(EditLockService.class);

  private PhotoService service(Path root) {
    return new PhotoService(repository, locks, mock(org.springframework.transaction.support.TransactionTemplate.class),
        new JsonMapper(), java.time.Clock.systemUTC(), root.toString());
  }

  @Test
  void rejectsUnverifiedRightsMetadataBeforeOpeningOrSavingFile() {
    PhotoService service = service(storage);
    JsonNode metadata = new JsonMapper().readTree("""
        {"sourceUrl":"https://example.org/a","creatorName":null,"licenseName":null,
         "licenseUrl":null,"usageNote":null,"rightsConfirmed":true}
        """);
    var file = new MockMultipartFile("file", "image.png", "image/png", "fake".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), file, metadata, null))
        .isInstanceOf(ApiException.class);
    verifyNoInteractions(locks, repository);
  }

  @Test
  void enforcesFileSizeBoundaryBeforeReadingOversizedData() throws Exception {
    PhotoService service = service(storage);
    JsonNode metadata = new JsonMapper().readTree("""
        {"sourceKind":"CC0","sourceUrl":"https://example.org/a","creatorName":null,"licenseName":"CC0 1.0",
         "licenseUrl":"https://creativecommons.org/publicdomain/zero/1.0/","usageNote":null,"rightsConfirmed":true}
        """);
    var session = new MockHttpSession();
    MultipartFile tooLarge = mock(MultipartFile.class);
    when(tooLarge.getSize()).thenReturn(10L * 1024 * 1024 + 1);
    assertThatThrownBy(() -> service.upload(1, 1, "token", session, tooLarge, metadata, null))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
    verify(tooLarge, never()).getBytes();

    var atLimit = new MockMultipartFile("file", "invalid.png", "image/png", new byte[10 * 1024 * 1024]);
    assertThatThrownBy(() -> service.upload(1, 1, "token", session, atLimit, metadata, null))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
    verifyNoInteractions(repository);
  }

  @ParameterizedTest
  @ValueSource(strings = {"file:///secret", "https://", "https://example.org/"})
  void rejectsInvalidUrlOrMissingRightsEvidenceBeforeOpeningFile(String url) {
    ObjectNode metadata = new JsonMapper().createObjectNode().put("sourceKind", "CC0")
        .put("sourceUrl", url).putNull("creatorName")
        .putNull("licenseName").putNull("licenseUrl").putNull("usageNote").put("rightsConfirmed", true);
    MultipartFile file = mock(MultipartFile.class);
    PhotoService service = service(storage);
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), file, metadata, null))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    verifyNoInteractions(file, locks, repository);
  }

  @Test
  void reportsSchemeRelativePhotoUrlBeforeMissingRightsEvidence() {
    ObjectNode metadata = new JsonMapper().createObjectNode().put("sourceUrl", "//example.org/a").putNull("creatorName")
        .putNull("licenseName").putNull("licenseUrl").putNull("usageNote").put("rightsConfirmed", true);
    PhotoService service = service(storage);
    MultipartFile file = mock(MultipartFile.class);
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), file, metadata, null))
        .isInstanceOfSatisfying(ApiException.class, error -> {
          assertThat(error.code()).isEqualTo("VALIDATION_FAILED");
          assertThat(error.violations()).extracting(v -> v.path()).containsExactly("/metadata/sourceUrl");
        });
    verifyNoInteractions(file, locks, repository);
  }

  @Test
  void rejectsMissingFieldsBlankLicenseAndUnsupportedLicenseUrl() {
    var json = new JsonMapper();
    ObjectNode metadata = json.createObjectNode().put("sourceKind", "CC0")
        .put("sourceUrl", "https://example.org/a").putNull("creatorName")
        .put("licenseName", "CC0").putNull("licenseUrl").putNull("usageNote").put("rightsConfirmed", true);
    PhotoService service = service(storage);
    MultipartFile file = mock(MultipartFile.class);
    metadata.put("licenseName", " ");
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), file, metadata, null)).isInstanceOf(ApiException.class);
    metadata.put("licenseName", "CC0").put("licenseUrl", "file:///secret");
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), file, metadata, null)).isInstanceOf(ApiException.class);
    metadata.remove("rightsConfirmed");
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), file, metadata, null)).isInstanceOf(ApiException.class);
    metadata.put("rightsConfirmed", "true").putNull("licenseUrl");
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), file, metadata, null)).isInstanceOf(ApiException.class);
    metadata.put("rightsConfirmed", true).put("sourceUrl", "https://example.org/a").put("creatorName", "x".repeat(201));
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), file, metadata, null)).isInstanceOf(ApiException.class);
    verifyNoInteractions(file, locks, repository);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void preservesRegistrationFailureEvenIfFileCleanupFails(boolean cleanupFails) throws Exception {
    PhotoService service = service(storage);
    JsonNode metadata = new JsonMapper().readTree("""
        {"sourceKind":"CC0","sourceUrl":"https://example.org/a","creatorName":null,"licenseName":"CC0 1.0",
         "licenseUrl":"https://creativecommons.org/publicdomain/zero/1.0/","usageNote":null,"rightsConfirmed":true}
        """);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", bytes);
    MockMultipartFile file = new MockMultipartFile("file", "image.png", "image/png", bytes.toByteArray());
    IllegalStateException failure = new IllegalStateException("DB registration failed");
    when(repository.register(anyLong(), anyString(), anyString(), anyString(), anyString(), any()))
        .thenAnswer(call -> {
          if (cleanupFails) {
            // 비어 있지 않은 디렉터리로 교체하여 운영체제 권한과 무관하게 삭제 실패를 재현한다.
            Path path = storage.resolve(call.getArgument(1, String.class));
            java.nio.file.Files.delete(path);
            java.nio.file.Files.createDirectory(path);
            java.nio.file.Files.createFile(path.resolve("child"));
          }
          throw failure;
        });
    when(locks.withLease(anyLong(), anyLong(), anyString(), any(), any()))
        .thenReturn(null).thenAnswer(call -> ((java.util.function.Supplier<?>) call.getArgument(4)).get());
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), file, metadata,
        new MockMultipartFile("evidence", "capture.png", "image/png", bytes.toByteArray()))).isSameAs(failure);
    if (cleanupFails) {
      assertThat(failure.getSuppressed()).hasSize(1);
      assertThat(failure.getSuppressed()[0]).isInstanceOf(java.io.IOException.class);
    } else {
      try (Stream<Path> files = java.nio.file.Files.walk(storage)) {
        assertThat(files.filter(java.nio.file.Files::isRegularFile)).isEmpty();
      }
    }
    verify(repository).register(eq(1L), anyString(), anyString(), anyString(), anyString(), any());
  }

  @Test
  void rejectsEmptyFilesMismatchedMimeAndUnavailableStorage() throws Exception {
    JsonNode metadata = new JsonMapper().readTree("""
        {"sourceKind":"CC0","sourceUrl":"https://example.org/a","creatorName":null,"licenseName":"CC0 1.0",
         "licenseUrl":"https://creativecommons.org/publicdomain/zero/1.0/","usageNote":null,"rightsConfirmed":true}
        """);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", bytes);
    MockHttpSession session = new MockHttpSession();
    PhotoService service = service(storage);
    var empty = new MockMultipartFile("file", "empty.png", "image/png", new byte[0]);
    assertThatThrownBy(() -> service.upload(1, 1, "token", session, empty, metadata, null))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
    var wrongType = new MockMultipartFile("file", "image.png", "image/jpeg", bytes.toByteArray());
    assertThatThrownBy(() -> service.upload(1, 1, "token", session, wrongType, metadata, null))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
    Path invalidRoot = java.nio.file.Files.writeString(storage.resolve("not-a-directory"), "file");
    PhotoService blocked = service(invalidRoot.resolve("photos"));
    var valid = new MockMultipartFile("file", "image.png", "image/png", bytes.toByteArray());
    assertThatThrownBy(() -> blocked.upload(1, 1, "token", session, valid, metadata, null))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR));
    verifyNoInteractions(repository);
  }

  @Test
  void rejectsNullMetadataAndValidatesEachOptionalFieldType() {
    PhotoService service = service(storage);
    var json = new JsonMapper();
    MultipartFile file = mock(MultipartFile.class);
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), file, json.readTree("null"), null))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    for (String key : new String[]{"creatorName", "licenseName", "licenseUrl", "usageNote"}) {
      ObjectNode metadata = json.createObjectNode().put("sourceKind", "CC0")
          .put("sourceUrl", "https://example.org/a").putNull("creatorName")
          .put("licenseName", "CC0").putNull("licenseUrl").putNull("usageNote").put("rightsConfirmed", true);
      metadata.put(key, 42);
      assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), file, metadata, null))
          .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    }
    verifyNoInteractions(file, locks, repository);
  }

  @Test
  void rejectsImageDimensionsAbovePixelLimitBeforeDecoding() throws Exception {
    JsonNode metadata = new JsonMapper().readTree("""
        {"sourceKind":"CC0","sourceUrl":"https://example.org/a","creatorName":null,"licenseName":"CC0 1.0",
         "licenseUrl":"https://creativecommons.org/publicdomain/zero/1.0/","usageNote":null,"rightsConfirmed":true}
        """);
    var bytes = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", bytes);
    byte[] png = bytes.toByteArray();
    java.nio.ByteBuffer.wrap(png).putInt(16, 8001).putInt(20, 5000);
    var crc = new java.util.zip.CRC32();
    crc.update(png, 12, 17);
    java.nio.ByteBuffer.wrap(png).putInt(29, (int) crc.getValue());
    var file = new MockMultipartFile("file", "oversized.png", "image/png", png);
    assertThatThrownBy(() -> service(storage)
        .upload(1, 1, "token", new MockHttpSession(), file, metadata, null))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
    verifyNoInteractions(repository);
  }

  @Test
  void rejectsUnsupportedGifAndReportsReadFailureWithoutWriting() throws Exception {
    JsonNode metadata = new JsonMapper().readTree("""
        {"sourceKind":"CC0","sourceUrl":"https://example.org/a","creatorName":null,"licenseName":"CC0 1.0",
         "licenseUrl":"https://creativecommons.org/publicdomain/zero/1.0/","usageNote":null,"rightsConfirmed":true}
        """);
    var output = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB), "gif", output);
    var gif = new MockMultipartFile("file", "a.gif", "image/gif", output.toByteArray());
    PhotoService service = service(storage);
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), gif, metadata, null))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("UNSUPPORTED_MEDIA_TYPE"));
    MultipartFile broken = mock(MultipartFile.class);
    when(broken.getSize()).thenReturn(1L);
    when(broken.getBytes()).thenThrow(new java.io.IOException("read error"));
    assertThatThrownBy(() -> service.upload(1, 1, "token", new MockHttpSession(), broken, metadata, null))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INTERNAL_ERROR"));
    verifyNoInteractions(repository);
    try (Stream<Path> files = java.nio.file.Files.walk(storage)) {
      assertThat(files.filter(java.nio.file.Files::isRegularFile)).isEmpty();
    }
  }
}
