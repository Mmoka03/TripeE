package com.tripee.backend.repository.admin.jpa;

import com.tripee.backend.entity.admin.PhotoAssetEntity;
import com.tripee.backend.repository.admin.PhotoRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 사진 엔티티를 관리자용 정보로 변환하고 파일 접근용 저장 키를 별도로 조회함. */
@Repository
@Profile("postgres")
@Transactional(readOnly = true)
public class JpaPhotoRepository implements PhotoRepository {
  private final PhotoAssetJpaRepository assets;

  public JpaPhotoRepository(PhotoAssetJpaRepository assets) { this.assets = assets; }

  /** 공개 여부와 관계없이 해당 도시의 사진을 ID 오름차순으로 반환함. */
  @Override
  public List<PhotoAsset> list(long cityId) {
    return assets.findByCityIdOrderByIdAsc(cityId).stream().map(JpaPhotoRepository::map).toList();
  }

  /** 공개 범위와 이미지 크기를 함께 적용하는 쿼리로 파일 키를 결정함. */
  @Override
  public Optional<String> storageKey(long id, boolean administrator, boolean large) {
    return assets.accessibleStorageKey(id, administrator, large);
  }

  /** 확인된 사진에만 DB 트랜잭션 시각을 기록하고 같은 트랜잭션의 JDBC 조회에 즉시 반영함. */
  @Override @Transactional
  public PhotoAsset insert(long cityId, String key, String sourceUrl, String creatorName, String licenseName,
                           String licenseUrl, String usageNote, boolean confirmed) {
    Instant checkedAt = confirmed ? assets.transactionTime().toInstant() : null;
    // 이후 JDBC 초안 저장·삭제가 같은 트랜잭션에서 바로 참조할 수 있게 flush함.
    return map(assets.saveAndFlush(new PhotoAssetEntity(cityId, key, sourceUrl, creatorName, licenseName,
        licenseUrl, usageNote, checkedAt)));
  }

  /** 파일 경로 대신 사진 ID로 만든 미디어 URL을 포함해 사진 정보를 구성함. */
  private static PhotoAsset map(PhotoAssetEntity entity) {
    String id = entity.id().toString();
    return new PhotoAsset(id, entity.cityId().toString(), "/api/v1/media/photo-assets/" + id,
        entity.sourceUrl(), entity.creatorName(), entity.licenseName(), entity.licenseUrl(),
        entity.usageNote(), entity.rightsCheckedAt());
  }
}
