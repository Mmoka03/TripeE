package com.tripee.backend.repository.admin.jpa;

import com.tripee.backend.entity.admin.PhotoAssetEntity;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

@Profile("postgres")
public interface PhotoAssetJpaRepository extends JpaRepository<PhotoAssetEntity, Long> {
  List<PhotoAssetEntity> findByCityIdOrderByIdAsc(long cityId);

  @Query(value = """
      SELECT CASE WHEN :large THEN coalesce(a.large_key,a.storage_key) ELSE a.storage_key END
      FROM tripee.photo_asset a
      WHERE a.id = :id AND (:admin OR (a.rights_checked_at IS NOT NULL AND a.blocked_at IS NULL AND EXISTS (
        SELECT 1 FROM tripee.city c JOIN tripee.revision_photo p ON p.revision_id=c.published_revision_id
        WHERE c.id=a.city_id AND c.visibility='PUBLIC' AND p.photo_asset_id=a.id)))
      """, nativeQuery = true)
  Optional<String> accessibleStorageKey(@Param("id") long id, @Param("admin") boolean administrator,
      @Param("large") boolean large);

  // JVM 시계 대신 기존 CURRENT_TIMESTAMP와 같은 PostgreSQL 트랜잭션 시각을 사용함.
  @Query("select current_timestamp")
  Timestamp transactionTime();
}
