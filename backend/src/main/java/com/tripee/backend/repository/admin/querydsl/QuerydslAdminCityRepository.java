package com.tripee.backend.repository.admin.querydsl;

import com.querydsl.core.Tuple;
import com.querydsl.core.types.Predicate;
import com.querydsl.core.types.dsl.Expressions;
import com.querydsl.core.types.dsl.StringExpression;
import com.querydsl.jpa.impl.JPAQuery;
import com.querydsl.jpa.impl.JPAQueryFactory;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.entity.city.QCityEntity;
import com.tripee.backend.entity.city.QCityRevisionEntity;
import com.tripee.backend.entity.city.QCountryEntity;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.jdbc.JdbcAdminCityCommands;
import com.tripee.backend.model.admin.CityModels.City;
import com.tripee.backend.model.admin.CityModels.Country;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 관리자용 도시 조회에는 Querydsl을 사용하고 감사 이력을 수반하는 변경은 JDBC로 처리함. */
@Repository
@Profile("postgres")
@Transactional(readOnly = true)
public class QuerydslAdminCityRepository implements AdminCityRepository {
  /** 공개 여부, 현재 초안과 게시본을 조회하기 위한 도시 경로임. */
  private static final QCityEntity C = QCityEntity.cityEntity;
  /** 국가명 검색과 소속 국가 정보 표시에 사용할 국가 경로임. */
  private static final QCountryEntity K = QCountryEntity.countryEntity;
  /** 같은 테이블을 두 번 조인해 게시본의 이름과 초안의 편집 버전을 한 행에서 구분함. */
  private static final QCityRevisionEntity P = new QCityRevisionEntity("published");
  /** 게시본과 별도로 초안의 편집 버전을 읽기 위한 리비전 별칭임. */
  private static final QCityRevisionEntity D = new QCityRevisionEntity("draft");
  private final JPAQueryFactory queries;
  private final JdbcAdminCityCommands commands;

  /**
   * 도시의 조회와 쓰기를 같은 영속성 환경에서 처리하도록 연결함.
   *
   * @param queries 도시 및 관련 엔티티의 조회 조건을 조합할 쿼리 팩토리
   * @param commands 도시 변경과 감사 기록을 함께 처리할 JDBC 명령 모음
   */
  public QuerydslAdminCityRepository(JPAQueryFactory queries, JdbcAdminCityCommands commands) {
    this.queries = queries;
    this.commands = commands;
  }

  /**
   * 도시와 첫 초안의 등록 및 감사 이력 작성을 같은 트랜잭션으로 처리함.
   *
   * @param countryId 도시가 속할 국가 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param nameKo 한국어 도시명. 미입력 시 {@code null}
   * @param nameEn 영어 도시명. 미입력 시 {@code null}
   * @param tagline 도시 한 줄 소개. 미입력 시 {@code null}
   * @param latitude 도 단위 위도. 위치 미입력 시 {@code null}
   * @param longitude 도 단위 경도. 위치 미입력 시 {@code null}
   * @return 새 비공개 도시 ID와 이 도시에 연결한 첫 초안 ID
   * @throws ApiException 지정한 국가가 등록되어 있지 않은 경우
   */
  @Override @Transactional
  public CreatedCityIds create(
      long countryId, long actorId, String nameKo, String nameEn, String tagline,
      BigDecimal latitude, BigDecimal longitude) {
    return commands.create(countryId, actorId, nameKo, nameEn, tagline, latitude, longitude);
  }

  /**
   * 공개 상태와 검색어 조건을 적용하고 다음 페이지 확인용 한 건을 포함해 ID 역순으로 조회함.
   *
   * @param before 직전 페이지 마지막 도시 ID. 해당 ID는 제외하며 첫 페이지는 {@code null}
   * @param state 공개 상태 필터. 빈 문자열이면 전체 상태
   * @param query 도시명 또는 국가명에 포함된 검색어. 빈 문자열이면 전체 조회
   * @param pageSize 한 페이지에 표시할 도시 수
   * @return 도시 ID 내림차순 목록. 다음 페이지가 있으면 한 건을 더 포함함
   */
  @Override
  public List<City> list(Long before, String state, String query, int pageSize) {
    return selectCity().where(before == null ? null : C.id.lt(before),
            state.isEmpty() ? null : C.visibility.eq(state), search(query))
        .orderBy(C.id.desc()).limit((long) pageSize + 1).fetch().stream().map(this::map).toList();
  }

  /**
   * 한영 도시명과 국가명을 대소문자 구분 없이 검색하고 도시명은 게시본 값을 우선함.
   *
   * @param query 한글 또는 영문 도시명·국가명 검색어
   * @return 부분 일치 조건. 검색어가 비면 조건을 생략하기 위한 {@code null}
   */
  private Predicate search(String query) {
    if (query.isEmpty()) return null;
    // DB의 lower와 부분 문자열 검색을 사용하여 %, _, 역슬래시도 일반 문자로 취급함.
    StringExpression needle = Expressions.asString(query).lower();
    return P.nameKo.coalesce(D.nameKo).coalesce("").lower().indexOf(needle).goe(0)
        .or(P.nameEn.coalesce(D.nameEn).coalesce("").lower().indexOf(needle).goe(0))
        .or(K.nameKo.lower().indexOf(needle).goe(0))
        .or(K.nameEn.lower().indexOf(needle).goe(0));
  }

  /**
   * 공개 여부와 관계없이 도시를 조회하고 해당 ID가 없으면 도시 없음 오류를 반환함.
   *
   * @param id 공개 여부와 관계없이 조회할 도시 ID
   * @return 도시 상태와 초안·게시본의 버전 정보를 담은 관리자용 요약
   * @throws ApiException 도시가 없거나 이미 삭제된 경우
   */
  @Override
  public City find(long id) {
    Tuple row = selectCity().where(C.id.eq(id)).fetchOne();
    if (row == null) throw new ApiException(HttpStatus.NOT_FOUND, "CITY_NOT_FOUND", "도시를 찾을 수 없어요.");
    return map(row);
  }

  /**
   * 게시본과 초안을 각각 외부 조인해 게시본 이름과 초안 편집 버전을 함께 조회함.
   *
   * @return 검색 조건과 정렬을 추가하기 전의 도시 조회 쿼리
   */
  private JPAQuery<Tuple> selectCity() {
    // 엔티티 대신 값을 투영하므로 같은 트랜잭션에서 JDBC로 갱신한 값도 다시 조회됨.
    return queries.select(C.id, C.visibility, C.publishedRevisionId, C.draftRevisionId,
            C.publishedSafetyRevisionId, K.id, K.code, K.nameKo, K.nameEn,
            P.nameKo.coalesce(D.nameKo), P.nameEn.coalesce(D.nameEn), D.editVersion)
        .from(C).join(K).on(K.id.eq(C.countryId))
        .leftJoin(P).on(P.id.eq(C.publishedRevisionId))
        .leftJoin(D).on(D.id.eq(C.draftRevisionId));
  }

  /**
   * 도시 상세와 목록에서 같은 표현으로 버전과 이름을 전달함.
   *
   * @param row 게시본과 초안을 함께 조회한 도시 한 행
   * @return 식별자와 버전을 문자열로 변환한 도시 요약
   */
  private City map(Tuple row) {
    return new City(text(row.get(C.id)), new Country(text(row.get(K.id)), row.get(K.code), row.get(K.nameKo), row.get(K.nameEn)),
        row.get(C.visibility), row.get(P.nameKo.coalesce(D.nameKo)), row.get(P.nameEn.coalesce(D.nameEn)),
        text(row.get(C.publishedRevisionId)), text(row.get(C.draftRevisionId)), text(row.get(D.editVersion)),
        text(row.get(C.publishedSafetyRevisionId)));
  }

  /**
   * JSON에서 큰 정수의 정밀도를 보존하고 없는 참조는 비워 둠.
   *
   * @param value 식별자 또는 버전 번호. 연결된 값이 없으면 {@code null}
   * @return 십진수 문자열. 입력이 비어 있으면 {@code null}
   */
  private static String text(Long value) { return value == null ? null : value.toString(); }

  /**
   * 게시본이 있으면 해당 리비전만 대상으로 한영 이름과 위도 및 경도의 존재 여부를 확인함.
   *
   * @param cityId 대상 도시 ID
   * @return 표시할 리비전에 한영 이름과 좌표가 모두 있으면 참
   */
  @Override
  public boolean hasDisplayableRevision(long cityId) {
    QCityRevisionEntity r = QCityRevisionEntity.cityRevisionEntity;
    return queries.selectOne().from(C).join(r).on(r.id.eq(C.publishedRevisionId.coalesce(C.draftRevisionId)))
        .where(C.id.eq(cityId), r.nameKo.isNotNull(), r.nameEn.isNotNull(), r.latitude.isNotNull(), r.longitude.isNotNull())
        .fetchFirst() != null;
  }

  /**
   * 공개 상태 변경 후 도시를 다시 읽어 같은 트랜잭션에서 변경 전후 정보를 기록함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param visibility 전환할 비공개 또는 준비 중 상태
   * @param before 상태 변경 직전에 읽은 관리자용 도시 정보
   */
  @Override @Transactional
  public void changeVisibility(long cityId, long actorId, String visibility, City before) {
    // 감사 기록에 요청값이 아닌 DB에 실제로 반영된 변경 결과를 남기기 위해 갱신 후 다시 조회함.
    commands.setVisibility(cityId, visibility);
    commands.recordVisibility(cityId, actorId, before, find(cityId));
  }

  /**
   * 삭제 이력 작성과 사진 정리 등록, 도시 삭제를 하나의 쓰기 트랜잭션으로 처리함.
   *
   * @param cityId 잠금과 버전 확인을 마친 삭제 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   */
  @Override @Transactional
  public void delete(long cityId, long actorId) { commands.delete(cityId, actorId); }
}
