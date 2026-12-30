package com.tripee.backend.repository.admin;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 도시별 사진 등록과 조회, 접근 권한에 따른 파일 키 선택을 담당함. */
public interface PhotoRepository {
  /** 도시에 등록된 사진과 각 사진의 출처 및 권리 확인 정보를 조회함. */
  List<PhotoAsset> list(long cityId);
  /** 요청자의 접근 권한을 적용해 기본 크기 사진의 저장 키를 반환함. */
  default Optional<String> storageKey(long id, boolean administrator) {
    return storageKey(id, administrator, false);
  }
  /** 관리자 여부와 요청한 이미지 크기에 따라 접근 가능한 파일의 저장 키를 조회함. */
  Optional<String> storageKey(long id, boolean administrator, boolean large);
  /** 도시에 사진을 등록하고 권리 확인 여부에 따라 검수 시각을 기록함. */
  PhotoAsset insert(long cityId, String key, String sourceUrl, String creatorName, String licenseName,
                    String licenseUrl, String usageNote, boolean confirmed);

  /** 저장 키를 노출하지 않고 사진 조회 URL과 출처 및 이용 조건을 전달함. */
  record PhotoAsset(String id, String cityId, String imageUrl, String sourceUrl,
                    String creatorName, String licenseName, String licenseUrl,
                    String usageNote, Instant rightsCheckedAt) {}
}
