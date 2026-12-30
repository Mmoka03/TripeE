package com.tripee.backend.repository.admin.jpa;

import com.tripee.backend.repository.admin.PhotoCleanupRepository;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 정리 대상 조회와 처리 결과 반영에 각각 읽기 및 쓰기 트랜잭션을 적용함. */
@Repository
@Profile("postgres")
@Transactional(readOnly = true)
public class JpaPhotoCleanupRepository implements PhotoCleanupRepository {
  private final PhotoCleanupJobJpaRepository jobs;

  public JpaPhotoCleanupRepository(PhotoCleanupJobJpaRepository jobs) { this.jobs = jobs; }

  /** 한 번에 처리할 파일 키를 최대 100건까지 조회함. */
  @Override
  public List<String> pending() { return jobs.pending(Pageable.ofSize(100)); }

  /** 파일 정리 실패를 기록하고 재시도 가능 여부를 대기열에 반영함. */
  @Override @Transactional
  public void failed(String key, boolean retryable) { jobs.recordFailure(key, retryable); }

  /** 호출자가 파일 정리를 마친 저장 키를 대기열에서 삭제함. */
  @Override @Transactional
  public void completed(String key) { jobs.deleteCompleted(key); }
}
