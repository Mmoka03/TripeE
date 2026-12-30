package com.tripee.backend.repository.admin;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 도시별 사진 등록과 조회, 접근 권한에 따른 파일 키 선택을 담당함. */
public interface PhotoRepository {
  /**
   * 도시에 등록된 사진과 각 사진의 출처 및 권리 확인 정보를 조회함.
   *
   * @param cityId 대상 도시 ID
   * @return 도시에 등록한 사진 정보 목록. 등록한 사진이 없으면 빈 목록
   */
  List<PhotoAsset> list(long cityId);
  /**
   * 요청자의 접근 권한을 적용해 기본 크기 사진의 저장 키를 반환함.
   *
   * @param id 등록한 사진 자산 ID
   * @param administrator 유효한 관리자 인증을 확인했으면 참
   * @return 지정한 크기의 가공 사진 저장 키. 사진이 없거나 접근 범위 밖이면 빈 결과
   */
  default Optional<String> storageKey(long id, boolean administrator) {
    return storageKey(id, administrator, false);
  }
  /**
   * 관리자 여부와 요청한 이미지 크기에 따라 접근 가능한 파일의 저장 키를 조회함.
   *
   * @param id 등록한 사진 자산 ID
   * @param administrator 유효한 관리자 인증을 확인했으면 참
   * @param large 확대용 크기를 요청하면 참. 대형 키가 없으면 기본 키를 사용함
   * @return 지정한 크기의 가공 사진 저장 키. 사진이 없거나 접근 범위 밖이면 빈 결과
   */
  Optional<String> storageKey(long id, boolean administrator, boolean large);
  /**
   * 도시에 사진을 등록하고 권리 확인 여부에 따라 검수 시각을 기록함.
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
  PhotoAsset insert(long cityId, String key, String sourceUrl, String creatorName, String licenseName,
                    String licenseUrl, String usageNote, boolean confirmed);

  /**
   * 저장 키를 노출하지 않고 사진 조회 URL과 출처 및 이용 조건을 전달함.
   *
   * @param id 등록한 사진 자산 ID
   * @param cityId 대상 도시 ID
   * @param imageUrl 기본 크기로 가공한 사진의 조회 주소
   * @param sourceUrl 사진 원문 주소. 외부 출처가 없으면 {@code null}
   * @param creatorName 출처에 표기한 저작자 이름
   * @param licenseName 이용 허락의 명칭과 버전
   * @param licenseUrl 해당 라이선스의 공식 주소
   * @param usageNote 이용 근거 및 조건을 기록하는 내부 메모
   * @param rightsCheckedAt 최근 권리 검수 시각. 미검수 또는 차단 후 재검수 전에는 {@code null}
   */
  record PhotoAsset(String id, String cityId, String imageUrl, String sourceUrl,
                    String creatorName, String licenseName, String licenseUrl,
                    String usageNote, Instant rightsCheckedAt) {}
}
