package com.tripee.backend.admin;

import com.tripee.backend.repository.admin.PhotoRepository;
import com.tripee.backend.service.admin.PhotoFileService;
import com.tripee.backend.common.exception.ApiException;
import java.nio.file.Files;
import java.nio.file.FileSystemException;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 저장 경로, 파일 크기와 실제 이미지 형식을 기준으로 사진 제공 여부를 검증함. */
@Tag("service")
class PhotoFileServiceTest {
  @TempDir Path temporary;
  private final PhotoRepository repository = mock(PhotoRepository.class);

  /** 확장자가 없는 PNG는 헤더로 식별하고 저장소 외부 경로, 잘못된 파일 형식과 미등록 키에는 404를 반환하는지 확인함. */
  @Test
  void servesOnlyImagesInsideStorageAndUsesFileSignature() throws Exception {
    Path storage = Files.createDirectory(temporary.resolve("photos"));
    Path outside = Files.write(temporary.resolve("outside.png"), new byte[] {(byte) 137,80,78,71,13,10,26,10});
    Files.write(storage.resolve("image"), Files.readAllBytes(outside));
    Files.writeString(storage.resolve("invalid"), "not an image");
    when(repository.storageKey(1, false, false)).thenReturn(Optional.of("image"));
    when(repository.storageKey(2, false, false)).thenReturn(Optional.of("../outside.png"));
    when(repository.storageKey(4, false, false)).thenReturn(Optional.of("invalid"));
    when(repository.storageKey(5, false, false)).thenReturn(Optional.empty());
    var service = new PhotoFileService(repository, storage.toString());

    assertThat(service.read(1, false).mediaType()).isEqualTo(MediaType.IMAGE_PNG);
    for (long id : new long[] {2, 4, 5}) {
      assertThatThrownBy(() -> service.read(id, false)).isInstanceOfSatisfying(ApiException.class,
          e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }
  }

  /** 저장소 안의 심볼릭 링크가 외부 파일을 가리키면 접근이 차단되는지 확인함. */
  @Test
  void rejectsSymbolicLinkEscapingStorage() throws Exception {
    Path storage = Files.createDirectory(temporary.resolve("photos"));
    Path outside = Files.write(temporary.resolve("outside.png"), new byte[] {(byte) 137,80,78,71,13,10,26,10});
    try {
      Files.createSymbolicLink(storage.resolve("link"), outside);
    } catch (FileSystemException | UnsupportedOperationException unavailable) {
      // Windows에서 링크 생성 권한이 없더라도 나머지 파일 접근 검사는 실행함. Linux CI 실패는 유지함.
      if (System.getProperty("os.name").startsWith("Windows")) {
        org.junit.jupiter.api.Assumptions.assumeTrue(false,
            "Windows 파일시스템에서 심볼릭 링크를 만들 수 없음: " + unavailable.getMessage());
      }
      throw unavailable;
    }
    when(repository.storageKey(3, false, false)).thenReturn(Optional.of("link"));
    var service = new PhotoFileService(repository, storage.toString());
    assertThatThrownBy(() -> service.read(3, false)).isInstanceOfSatisfying(ApiException.class,
        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
  }

  /** JPEG와 WebP 헤더를 식별하고 빈 파일, 용량을 넘긴 파일과 누락된 파일은 관리자 요청에서도 거절하는지 확인함. */
  @Test
  void recognizesJpegAndWebpAndRejectsEmptyOversizedAndMissingFiles() throws Exception {
    Path storage = Files.createDirectory(temporary.resolve("media"));
    Files.write(storage.resolve("jpeg"), new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff});
    Files.write(storage.resolve("webp"), new byte[] {'R','I','F','F',0,0,0,0,'W','E','B','P'});
    Files.write(storage.resolve("empty"), new byte[0]);
    try (var file = new java.io.RandomAccessFile(storage.resolve("oversized").toFile(), "rw")) {
      file.setLength(10L * 1024 * 1024 + 1);
    }
    when(repository.storageKey(1, true, false)).thenReturn(Optional.of("jpeg"));
    when(repository.storageKey(2, true, false)).thenReturn(Optional.of("webp"));
    when(repository.storageKey(3, true, false)).thenReturn(Optional.of("empty"));
    when(repository.storageKey(4, true, false)).thenReturn(Optional.of("oversized"));
    when(repository.storageKey(5, true, false)).thenReturn(Optional.of("missing"));
    var service = new PhotoFileService(repository, storage.toString());
    assertThat(service.read(1, true).mediaType()).isEqualTo(MediaType.IMAGE_JPEG);
    assertThat(service.read(2, true).mediaType()).isEqualTo(MediaType.parseMediaType("image/webp"));
    for (long id : new long[] {3, 4, 5}) {
      assertThatThrownBy(() -> service.read(id, true)).isInstanceOfSatisfying(ApiException.class,
          e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }
  }

  /** 정확히 10 MiB인 사진은 허용하고 디렉터리나 존재하지 않는 저장소는 리소스 없음으로 처리하는지 확인함. */
  @Test
  void permitsFileAtSizeLimitButRejectsDirectoryAndMissingRoot() throws Exception {
    Path storage = Files.createDirectory(temporary.resolve("limits"));
    Path atLimit = storage.resolve("limit.png");
    try (var file = new java.io.RandomAccessFile(atLimit.toFile(), "rw")) {
      file.write(new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10});
      file.setLength(10L * 1024 * 1024);
    }
    Files.createDirectory(storage.resolve("directory"));
    when(repository.storageKey(1, false, false)).thenReturn(Optional.of("limit.png"));
    when(repository.storageKey(2, false, false)).thenReturn(Optional.of("directory"));
    var service = new PhotoFileService(repository, storage.toString());
    assertThat(service.read(1, false).bytes()).hasSize(10 * 1024 * 1024);
    assertThatThrownBy(() -> service.read(2, false)).isInstanceOfSatisfying(ApiException.class,
        error -> assertThat(error.code()).isEqualTo("RESOURCE_NOT_FOUND"));
    var missingRoot = new PhotoFileService(repository, temporary.resolve("missing-root").toString());
    assertThatThrownBy(() -> missingRoot.read(1, false)).isInstanceOfSatisfying(ApiException.class,
        error -> assertThat(error.code()).isEqualTo("RESOURCE_NOT_FOUND"));
  }
}
