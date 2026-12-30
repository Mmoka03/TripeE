package com.tripee.backend.service.admin;

import com.tripee.backend.repository.admin.jdbc.PhotoRetentionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 사용하지 않는 사진과 보존 기간이 끝난 권리 증빙을 정리하는 일정을 관리함. */
@Service
@Profile("postgres")
public class PhotoRetentionService {
  private final PhotoRetentionRepository repository;
  private final int days;

  public PhotoRetentionService(PhotoRetentionRepository repository,
      @Value("${tripee.photos.evidence-retention-days:0}") int days) {
    this.repository = repository;
    this.days = days;
  }

  /** 연결이 끊긴 사진을 먼저 정리하고 보존 일수가 양수일 때만 만료된 증빙을 처리함. */
  @Scheduled(fixedDelayString = "${tripee.photos.retention-delay-ms:3600000}", initialDelay = 60000)
  public void cleanup() {
    repository.unlinked().forEach(repository::removeUnlinked);
    if (days > 0) repository.expired(days).forEach(ref -> repository.removeExpired(ref, days));
  }
}
