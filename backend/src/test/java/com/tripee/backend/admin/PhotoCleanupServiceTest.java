package com.tripee.backend.admin;

import com.tripee.backend.repository.admin.PhotoCleanupRepository;
import com.tripee.backend.service.admin.PhotoCleanupService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** 사진 정리 작업의 파일 삭제 결과와 대기열 완료 처리가 일치하는지 검증함. */
@Tag("service")
class PhotoCleanupServiceTest {
  @TempDir Path root;

  /** 정상 파일은 삭제 후 완료 처리하고 저장소 밖을 가리키는 경로는 완료 처리하지 않는지 확인함. */
  @Test
  void deletesQueuedFileAndKeepsInvalidPathForFurtherInspection() throws Exception {
    PhotoCleanupRepository jobs = mock(PhotoCleanupRepository.class);
    Path photo = Files.writeString(root.resolve("photo.png"), "test");
    when(jobs.pending()).thenReturn(List.of("photo.png", "../outside.png"));

    new PhotoCleanupService(jobs, root.toString()).cleanup();

    assertThat(photo).doesNotExist();
    verify(jobs).completed("photo.png");
    verify(jobs, never()).completed("../outside.png");
  }

  /** 비어 있지 않아 삭제에 실패한 디렉터리는 원인을 제거하고 재시도한 뒤에만 완료 처리되는지 확인함. */
  @Test
  void retriesAfterFileDeletionFails() throws Exception {
    PhotoCleanupRepository jobs = mock(PhotoCleanupRepository.class);
    Path directory = Files.createDirectory(root.resolve("pending"));
    Path child = Files.writeString(directory.resolve("child"), "blocks deletion");
    when(jobs.pending()).thenReturn(List.of("pending"));
    var service = new PhotoCleanupService(jobs, root.toString());
    service.cleanup();
    assertThat(directory).exists();
    verify(jobs, never()).completed("pending");
    Files.delete(child);
    service.cleanup();
    assertThat(directory).doesNotExist();
    verify(jobs).completed("pending");
  }
}
