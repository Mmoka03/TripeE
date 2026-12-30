package com.tripee.backend.repository.admin;

import com.tripee.backend.model.admin.CityModels.City;
import java.math.BigDecimal;
import java.util.List;

/** 관리자용 도시 조회와 초안 생성, 공개 상태 변경 및 삭제를 담당함. */
public interface AdminCityRepository {
  /** 새 도시와 첫 초안을 각각 참조할 수 있도록 두 ID를 함께 반환함. */
  record CreatedCityIds(long cityId, long draftRevisionId) {}

  /** 도시 등록과 함께 첫 초안을 연결하고 생성 이력을 기록함. */
  CreatedCityIds create(
      long countryId, long actorId, String nameKo, String nameEn, String tagline,
      BigDecimal latitude, BigDecimal longitude);

  /** 다음 페이지 존재 여부를 판단할 수 있도록 최대 pageSize + 1건을 반환함. */
  List<City> list(Long before, String state, String query, int pageSize);
  /** 공개 상태와 게시본 및 초안의 버전 정보를 포함한 도시를 조회함. */
  City find(long id);
  /** 게시본을 우선하고 없으면 초안을 선택해 양쪽 언어의 도시명과 좌표가 모두 있는지 확인함. */
  boolean hasDisplayableRevision(long cityId);
  /** 공개 상태를 바꾸고 변경 전후의 도시 정보를 감사 이력에 저장함. */
  void changeVisibility(long cityId, long actorId, String visibility, City before);
  /** 삭제 직전 상태와 사진 정리 요청을 남기고 도시 및 관련 리비전을 삭제함. */
  void delete(long cityId, long actorId);
}
