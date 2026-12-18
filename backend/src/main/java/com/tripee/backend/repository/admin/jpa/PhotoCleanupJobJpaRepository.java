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
  @Query(value = """
      select j.storage_key from photo_cleanup_job j
      where not exists (select 1 from photo_asset a where j.storage_key in (a.storage_key,a.large_key,a.original_key))
        and not exists (select 1 from photo_rights_evidence e where e.evidence_key=j.storage_key)
      order by j.created_at
      """, nativeQuery = true)
  List<String> pending(Pageable page);

  @Modifying
  @Query("delete from PhotoCleanupJobEntity j where j.storageKey = :key")
  void deleteCompleted(@Param("key") String key);
}
