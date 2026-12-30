package com.tripee.backend.repository.admin;

import com.tripee.backend.model.admin.CityModels.City;
import java.math.BigDecimal;
import java.util.List;

/** 관리자용 도시 조회와 초안 생성, 공개 상태 변경 및 삭제를 담당함. */
public interface AdminCityRepository {
  /**
   * 새 도시와 첫 초안을 각각 참조할 수 있도록 두 ID를 함께 반환함.
   *
   * @param cityId 새로 등록된 도시의 ID. 편집권 획득에 사용함
   * @param draftRevisionId 새로 생성한 일반 초안의 리비전 ID
   */
  record CreatedCityIds(long cityId, long draftRevisionId) {}

  /**
   * 도시 등록과 함께 첫 초안을 연결하고 생성 이력을 기록함.
   *
   * @param countryId 도시가 속할 국가 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param nameKo 한국어 도시명. 미입력 시 {@code null}
   * @param nameEn 영어 도시명. 미입력 시 {@code null}
   * @param tagline 도시 한 줄 소개. 미입력 시 {@code null}
   * @param latitude 도 단위 위도. 위치 미입력 시 {@code null}
   * @param longitude 도 단위 경도. 위치 미입력 시 {@code null}
   * @return 새 비공개 도시 ID와 이 도시에 연결한 첫 초안 ID
   * @throws com.tripee.backend.common.exception.ApiException 지정한 국가가 등록되어 있지 않은 경우
   */
  CreatedCityIds create(
      long countryId, long actorId, String nameKo, String nameEn, String tagline,
      BigDecimal latitude, BigDecimal longitude);

  /**
   * 다음 페이지 존재 여부를 판단할 수 있도록 최대 pageSize + 1건을 반환함.
   *
   * @param before 직전 페이지 마지막 도시 ID. 해당 ID는 제외하며 첫 페이지는 {@code null}
   * @param state 공개 상태 필터. 빈 문자열이면 전체 상태
   * @param query 도시명 또는 국가명에 포함된 검색어. 빈 문자열이면 전체 조회
   * @param pageSize 한 페이지에 표시할 도시 수
   * @return 도시 ID 내림차순 목록. 다음 페이지가 있으면 한 건을 더 포함함
   */
  List<City> list(Long before, String state, String query, int pageSize);
  /**
   * 공개 상태와 게시본 및 초안의 버전 정보를 포함한 도시를 조회함.
   *
   * @param id 공개 여부와 관계없이 조회할 도시 ID
   * @return 도시 상태와 초안·게시본의 버전 정보를 담은 관리자용 요약
   * @throws com.tripee.backend.common.exception.ApiException 도시가 없거나 이미 삭제된 경우
   */
  City find(long id);
  /**
   * 게시본을 우선하고 없으면 초안을 선택해 양쪽 언어의 도시명과 좌표가 모두 있는지 확인함.
   *
   * @param cityId 대상 도시 ID
   * @return 표시할 리비전에 한영 이름과 좌표가 모두 있으면 참
   */
  boolean hasDisplayableRevision(long cityId);
  /**
   * 공개 상태를 바꾸고 변경 전후의 도시 정보를 감사 이력에 저장함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param visibility 전환할 비공개 또는 준비 중 상태
   * @param before 상태 변경 직전에 읽은 관리자용 도시 정보
   */
  void changeVisibility(long cityId, long actorId, String visibility, City before);
  /**
   * 삭제 직전 상태와 사진 정리 요청을 남기고 도시 및 관련 리비전을 삭제함.
   *
   * @param cityId 잠금과 버전 확인을 마친 삭제 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   */
  void delete(long cityId, long actorId);
}
