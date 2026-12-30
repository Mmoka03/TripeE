package com.tripee.backend.repository.admin.jpa;

import com.tripee.backend.entity.admin.PhotoCleanupJobEntity;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** 사진 정리 작업의 실행 대상과 재시도 일정을 저장 키별로 관리함. */
@Profile("postgres")
public interface PhotoCleanupJobJpaRepository extends Repository<PhotoCleanupJobEntity, String> {
  /**
   * 실행 시각이 된 항목에서 사진이나 증빙이 참조하는 파일을 빼고 예정 시각 순으로 조회함.
   *
   * @param page 대기열에서 읽을 페이지와 작업 수
   * @return 실행 예정 시각이 빠른 삭제 후보의 저장 키 목록. 대상이 없으면 빈 목록
   */
  @Query(value = """
      select j.storage_key from photo_cleanup_job j
      where j.next_attempt_at <= CURRENT_TIMESTAMP
        and not exists (select 1 from photo_asset a where j.storage_key in (a.storage_key,a.large_key,a.original_key))
        and not exists (select 1 from photo_rights_evidence e where e.evidence_key=j.storage_key)
      order by j.next_attempt_at, j.created_at, j.storage_key
      """, nativeQuery = true)
  List<String> pending(Pageable page);

  /**
   * 정리가 완료된 저장 키에 해당하는 작업 행을 삭제함.
   *
   * @param key 파일 삭제 작업을 식별하는 저장소 상대 키
   */
  @Modifying
  @Query("delete from PhotoCleanupJobEntity j where j.storageKey = :key")
  void deleteCompleted(@Param("key") String key);

  /**
   * 실행 시각이 된 작업의 재시도 간격을 두 배씩 늘리고 삭제 불가 키나 8회 연속 실패한 작업은 자동 재시도에서 제외함.
   *
   * @param key 파일 삭제 작업을 식별하는 저장소 상대 키
   * @param retryable 일시적 실패로 다시 시도할 수 있으면 참
   * @return 갱신된 작업 수. 해당 키가 없거나 이미 다음 회차로 연기됐으면 0
   */
  @Modifying
  @Query(value = """
      UPDATE photo_cleanup_job
      SET failure_count = failure_count + 1,
          next_attempt_at = CASE WHEN :retryable AND failure_count < 7
            THEN CURRENT_TIMESTAMP + interval '1 minute' * (1 << failure_count)
            ELSE NULL END
      WHERE storage_key = :key AND next_attempt_at <= CURRENT_TIMESTAMP
      """, nativeQuery = true)
  int recordFailure(@Param("key") String key, @Param("retryable") boolean retryable);
}
