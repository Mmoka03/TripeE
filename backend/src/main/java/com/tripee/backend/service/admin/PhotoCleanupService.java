package com.tripee.backend.service.admin;

import com.tripee.backend.repository.admin.PhotoCleanupRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 저장소에서 삭제할 사진 파일을 대기 목록에 따라 주기적으로 정리함. */
@Service
@Profile("postgres")
public class PhotoCleanupService {
  private static final Logger log = LoggerFactory.getLogger(PhotoCleanupService.class);
  private final PhotoCleanupRepository jobs;
  private final Path storage;

  /**
   * DB에서 예약한 파일 삭제를 지정된 저장소 안에서만 처리하도록 구성함.
   *
   * @param jobs 실행할 파일 키와 실패 이력을 관리하는 대기열 저장소
   * @param directory 사진 저장소의 기준 디렉터리 경로
   */
  public PhotoCleanupService(PhotoCleanupRepository jobs,
      @Value("${tripee.photos.directory:./data/photos}") String directory) {
    this.jobs = jobs;
    this.storage = Path.of(directory).toAbsolutePath().normalize();
  }

  /** 저장소 밖의 경로는 검토 대상으로 남기고 이미 사라진 파일은 삭제 완료로 처리함. */
  @Scheduled(fixedDelayString = "${tripee.photos.cleanup-delay-ms:60000}", initialDelay = 60000)
  public void cleanup() {
    for (String key : jobs.pending()) {
      try {
        Path candidate = storage.resolve(key).normalize();
        if (!candidate.startsWith(storage) || candidate.equals(storage)) {
          log.warn("Photo cleanup skipped an invalid storage key");
          jobs.failed(key, false);
          continue;
        }
        // 상위 디렉터리가 심볼릭 링크일 수 있으므로 실제 경로도 저장소 안인지 확인함.
        Path parent = candidate.getParent();
        if (Files.exists(parent) && (!parent.toRealPath().startsWith(storage.toRealPath()))) {
          log.warn("Photo cleanup skipped a path outside the storage directory");
          jobs.failed(key, false);
          continue;
        }
        Files.deleteIfExists(candidate);
        jobs.completed(key);
      } catch (java.nio.file.InvalidPathException failure) {
        jobs.failed(key, false);
        log.warn("Photo cleanup requires review of an invalid storage key");
      } catch (IOException | SecurityException failure) {
        jobs.failed(key, true);
        log.warn("Photo cleanup failed and was deferred for retry or review", failure);
      }
    }
  }
}
