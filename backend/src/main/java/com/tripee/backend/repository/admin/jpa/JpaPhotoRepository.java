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

  /**
   * 사진 조회와 파일 접근을 분리해 저장소 키가 사진 응답에 섞이지 않도록 구성함.
   *
   * @param assets 사진 메타데이터를 저장하고 접근 가능한 파일 키를 조회할 저장소
   */
  public JpaPhotoRepository(PhotoAssetJpaRepository assets) { this.assets = assets; }

  /**
   * 공개 여부와 관계없이 해당 도시의 사진을 ID 오름차순으로 반환함.
   *
   * @param cityId 대상 도시 ID
   * @return 도시에 등록한 사진 정보 목록. 등록한 사진이 없으면 빈 목록
   */
  @Override
  public List<PhotoAsset> list(long cityId) {
    return assets.findByCityIdOrderByIdAsc(cityId).stream().map(JpaPhotoRepository::map).toList();
  }

  /**
   * 공개 범위와 이미지 크기를 함께 적용하는 쿼리로 파일 키를 결정함.
   *
   * @param id 등록한 사진 자산 ID
   * @param administrator 유효한 관리자 인증을 확인했으면 참
   * @param large 확대용 크기를 요청하면 참. 대형 키가 없으면 기본 키를 사용함
   * @return 지정한 크기의 가공 사진 저장 키. 사진이 없거나 접근 범위 밖이면 빈 결과
   */
  @Override
  public Optional<String> storageKey(long id, boolean administrator, boolean large) {
    return assets.accessibleStorageKey(id, administrator, large);
  }

  /**
   * 확인된 사진에만 DB 트랜잭션 시각을 기록하고 같은 트랜잭션의 JDBC 조회에 즉시 반영함.
   *
   * @param cityId 대상 도시 ID
   * @param key 화면 표시용 이미지의 저장소 상대 키
   * @param sourceUrl 사진 원문 주소. 외부 출처가 없으면 {@code null}
   * @param creatorName 출처에 표기한 저작자 이름
   * @param licenseName 이용 허락의 명칭과 버전
   * @param licenseUrl 해당 라이선스의 공식 주소
   * @param usageNote 이용 근거 및 조건을 기록하는 내부 메모
   * @param confirmed 등록 시 권리 확인을 마쳤으면 참
   * @return 발급된 사진 ID와 조회 URL, 검수 상태가 포함된 사진 정보
   */
  @Override @Transactional
  public PhotoAsset insert(long cityId, String key, String sourceUrl, String creatorName, String licenseName,
                           String licenseUrl, String usageNote, boolean confirmed) {
    Instant checkedAt = confirmed ? assets.transactionTime().toInstant() : null;
    // 이후 JDBC 초안 저장·삭제가 같은 트랜잭션에서 바로 참조할 수 있게 flush함.
    return map(assets.saveAndFlush(new PhotoAssetEntity(cityId, key, sourceUrl, creatorName, licenseName,
        licenseUrl, usageNote, checkedAt)));
  }

  /**
   * 파일 경로 대신 사진 ID로 만든 미디어 URL을 포함해 사진 정보를 구성함.
   *
   * @param entity DB에 등록된 사진 자산
   * @return 조회 주소와 권리 정보를 포함한 사진 정보
   */
  private static PhotoAsset map(PhotoAssetEntity entity) {
    String id = entity.id().toString();
    return new PhotoAsset(id, entity.cityId().toString(), "/api/v1/media/photo-assets/" + id,
        entity.sourceUrl(), entity.creatorName(), entity.licenseName(), entity.licenseUrl(),
        entity.usageNote(), entity.rightsCheckedAt());
  }
}
