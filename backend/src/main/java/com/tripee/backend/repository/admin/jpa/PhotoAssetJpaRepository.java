package com.tripee.backend.repository.admin.jpa;

import com.tripee.backend.entity.admin.PhotoAssetEntity;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 사진 저장과 미디어 제공에 필요한 공개 조건 및 파일 키를 DB에서 조회함. */
@Profile("postgres")
public interface PhotoAssetJpaRepository extends JpaRepository<PhotoAssetEntity, Long> {
  /**
   * 한 도시의 사진 엔티티를 등록 ID가 작은 순서로 조회함.
   *
   * @param cityId 대상 도시 ID
   * @return 공개 여부에 관계없이 해당 도시에 등록된 사진 엔티티 목록
   */
  List<PhotoAssetEntity> findByCityIdOrderByIdAsc(long cityId);

  /**
   * 일반 요청에는 공개 도시의 현 게시본에 연결된 검수 완료·미차단 사진만 허용하고 대형 키가 없으면 기본 키를 사용함.
   *
   * @param id 등록한 사진 자산 ID
   * @param administrator 유효한 관리자 인증을 확인했으면 참
   * @param large 확대용 크기를 요청하면 참. 대형 키가 없으면 기본 키를 사용함
   * @return 지정한 크기의 가공 사진 저장 키. 사진이 없거나 접근 범위 밖이면 빈 결과
   */
  @Query(value = """
      SELECT CASE WHEN :large THEN coalesce(a.large_key,a.storage_key) ELSE a.storage_key END
      FROM tripee.photo_asset a
      WHERE a.id = :id AND (:admin OR (a.rights_checked_at IS NOT NULL AND a.blocked_at IS NULL AND EXISTS (
        SELECT 1 FROM tripee.city c JOIN tripee.revision_photo p ON p.revision_id=c.published_revision_id
        WHERE c.id=a.city_id AND c.visibility='PUBLIC' AND p.photo_asset_id=a.id)))
      """, nativeQuery = true)
  Optional<String> accessibleStorageKey(@Param("id") long id, @Param("admin") boolean administrator,
      @Param("large") boolean large);

  /**
   * 사진 권리 확인 시각으로 PostgreSQL의 {@code CURRENT_TIMESTAMP}와 같은 트랜잭션 시작 시각을 반환함.
   *
   * @return 사진 등록과 권리 검수에 사용할 DB 트랜잭션 시작 시각
   */
  @Query("select current_timestamp")
  Timestamp transactionTime();
}
