package com.tripee.backend.repository.admin.jpa;

import com.tripee.backend.entity.admin.PhotoCleanupJobEntity;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

@Profile("postgres")
public interface PhotoCleanupJobJpaRepository extends Repository<PhotoCleanupJobEntity, String> {
  @Query("""
      select j.storageKey from PhotoCleanupJobEntity j
      where j.nextAttemptAt <= CURRENT_TIMESTAMP
        and not exists (select 1 from PhotoAssetEntity a where a.storageKey = j.storageKey)
      order by j.nextAttemptAt, j.createdAt, j.storageKey
      """)
  List<String> pending(Pageable page);

  @Modifying
  @Query("delete from PhotoCleanupJobEntity j where j.storageKey = :key")
  void deleteCompleted(@Param("key") String key);

  // 삭제 불가 키와 8회 연속 실패한 건은 행을 보존하고 자동 재시도 대상에서 제외한다.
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
