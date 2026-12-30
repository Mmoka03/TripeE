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
  private static final QCityEntity C = QCityEntity.cityEntity;
  private static final QCountryEntity K = QCountryEntity.countryEntity;
  private static final QCityRevisionEntity P = new QCityRevisionEntity("published");
  private static final QCityRevisionEntity D = new QCityRevisionEntity("draft");
  private final JPAQueryFactory queries;
  private final JdbcAdminCityCommands commands;

  public QuerydslAdminCityRepository(JPAQueryFactory queries, JdbcAdminCityCommands commands) {
    this.queries = queries;
    this.commands = commands;
  }

  /** 도시와 첫 초안의 등록 및 감사 이력 작성을 같은 트랜잭션으로 처리함. */
  @Override @Transactional
  public CreatedCityIds create(
      long countryId, long actorId, String nameKo, String nameEn, String tagline,
      BigDecimal latitude, BigDecimal longitude) {
    return commands.create(countryId, actorId, nameKo, nameEn, tagline, latitude, longitude);
  }

  /** 공개 상태와 검색어 조건을 적용하고 다음 페이지 확인용 한 건을 포함해 ID 역순으로 조회함. */
  @Override
  public List<City> list(Long before, String state, String query, int pageSize) {
    return selectCity().where(before == null ? null : C.id.lt(before),
            state.isEmpty() ? null : C.visibility.eq(state), search(query))
        .orderBy(C.id.desc()).limit((long) pageSize + 1).fetch().stream().map(this::map).toList();
  }

  /** 한영 도시명과 국가명을 대소문자 구분 없이 검색하고 도시명은 게시본 값을 우선함. */
  private Predicate search(String query) {
    if (query.isEmpty()) return null;
    // DB의 lower와 부분 문자열 검색을 사용하여 %, _, 역슬래시도 일반 문자로 취급함.
    StringExpression needle = Expressions.asString(query).lower();
    return P.nameKo.coalesce(D.nameKo).coalesce("").lower().indexOf(needle).goe(0)
        .or(P.nameEn.coalesce(D.nameEn).coalesce("").lower().indexOf(needle).goe(0))
        .or(K.nameKo.lower().indexOf(needle).goe(0))
        .or(K.nameEn.lower().indexOf(needle).goe(0));
  }

  /** 공개 여부와 관계없이 도시를 조회하고 해당 ID가 없으면 도시 없음 오류를 반환함. */
  @Override
  public City find(long id) {
    Tuple row = selectCity().where(C.id.eq(id)).fetchOne();
    if (row == null) throw new ApiException(HttpStatus.NOT_FOUND, "CITY_NOT_FOUND", "도시를 찾을 수 없어요.");
    return map(row);
  }

  /** 게시본과 초안을 각각 외부 조인해 게시본 이름과 초안 편집 버전을 함께 조회함. */
  private JPAQuery<Tuple> selectCity() {
    // 엔티티 대신 값을 투영하므로 같은 트랜잭션에서 JDBC로 갱신한 값도 다시 조회됨.
    return queries.select(C.id, C.visibility, C.publishedRevisionId, C.draftRevisionId,
            C.publishedSafetyRevisionId, K.id, K.code, K.nameKo, K.nameEn,
            P.nameKo.coalesce(D.nameKo), P.nameEn.coalesce(D.nameEn), D.editVersion)
        .from(C).join(K).on(K.id.eq(C.countryId))
        .leftJoin(P).on(P.id.eq(C.publishedRevisionId))
        .leftJoin(D).on(D.id.eq(C.draftRevisionId));
  }

  private City map(Tuple row) {
    return new City(text(row.get(C.id)), new Country(text(row.get(K.id)), row.get(K.code), row.get(K.nameKo), row.get(K.nameEn)),
        row.get(C.visibility), row.get(P.nameKo.coalesce(D.nameKo)), row.get(P.nameEn.coalesce(D.nameEn)),
        text(row.get(C.publishedRevisionId)), text(row.get(C.draftRevisionId)), text(row.get(D.editVersion)),
        text(row.get(C.publishedSafetyRevisionId)));
  }

  private static String text(Long value) { return value == null ? null : value.toString(); }

  /** 게시본이 있으면 해당 리비전만 대상으로 한영 이름과 위도 및 경도의 존재 여부를 확인함. */
  @Override
  public boolean hasDisplayableRevision(long cityId) {
    QCityRevisionEntity r = QCityRevisionEntity.cityRevisionEntity;
    return queries.selectOne().from(C).join(r).on(r.id.eq(C.publishedRevisionId.coalesce(C.draftRevisionId)))
        .where(C.id.eq(cityId), r.nameKo.isNotNull(), r.nameEn.isNotNull(), r.latitude.isNotNull(), r.longitude.isNotNull())
        .fetchFirst() != null;
  }

  /** 공개 상태 변경 후 도시를 다시 읽어 같은 트랜잭션에서 변경 전후 정보를 기록함. */
  @Override @Transactional
  public void changeVisibility(long cityId, long actorId, String visibility, City before) {
    commands.setVisibility(cityId, visibility);
    commands.recordVisibility(cityId, actorId, before, find(cityId));
  }

  /** 삭제 이력 작성과 사진 정리 등록, 도시 삭제를 하나의 쓰기 트랜잭션으로 처리함. */
  @Override @Transactional
  public void delete(long cityId, long actorId) { commands.delete(cityId, actorId); }
}
