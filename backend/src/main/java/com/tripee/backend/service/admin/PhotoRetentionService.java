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

  /**
   * 사진과 증빙의 사용 종료 시점에 따른 정리 대상을 구성함.
   *
   * @param repository 미연결 자산과 만료 증빙의 선별·삭제 저장소
   * @param days 공개 종료 후 증빙 보존 일수, 0 이하이면 기간에 따른 자동 폐기를 중지함
   */
  public PhotoRetentionService(PhotoRetentionRepository repository,
      @Value("${tripee.photos.evidence-retention-days:0}") int days) {
    this.repository = repository;
    this.days = days;
  }

  /** 업로드한 지 24시간 이상 지난 미사용 사진을 먼저 정리하고 보존 일수가 양수일 때만 만료 증빙을 처리함. */
  @Scheduled(fixedDelayString = "${tripee.photos.retention-delay-ms:3600000}", initialDelay = 60000)
  public void cleanup() {
    // 한 번이라도 도시 버전에 연결된 사진은 현재 연결이 없어도 미사용 사진에서 제외함.
    repository.unlinked().forEach(repository::removeUnlinked);
    if (days > 0) repository.expired(days).forEach(ref -> repository.removeExpired(ref, days));
  }
}
