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

  /**
   * 삭제 대기열을 제한된 단위로 읽고 처리 결과를 개별 반영하도록 구성함.
   *
   * @param jobs 파일 키별 작업의 실행 시각과 재시도 횟수를 관리할 저장소
   */
  public JpaPhotoCleanupRepository(PhotoCleanupJobJpaRepository jobs) { this.jobs = jobs; }

  /**
   * 한 번에 처리할 파일 키를 최대 100건까지 조회함.
   *
   * @return 실행 예정 시각이 빠른 삭제 후보의 저장 키 목록. 대상이 없으면 빈 목록
   */
  @Override
  public List<String> pending() { return jobs.pending(Pageable.ofSize(100)); }

  /**
   * 파일 정리 실패를 기록하고 재시도 가능 여부를 대기열에 반영함.
   *
   * @param key 파일 삭제 작업을 식별하는 저장소 상대 키
   * @param retryable 일시적 실패로 다시 시도할 수 있으면 참
   */
  @Override @Transactional
  public void failed(String key, boolean retryable) { jobs.recordFailure(key, retryable); }

  /**
   * 호출자가 파일 정리를 마친 저장 키를 대기열에서 삭제함.
   *
   * @param key 파일 삭제 작업을 식별하는 저장소 상대 키
   */
  @Override @Transactional
  public void completed(String key) { jobs.deleteCompleted(key); }
}
