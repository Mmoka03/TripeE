package com.tripee.backend.repository.city.querydsl;

import com.querydsl.jpa.impl.JPAQueryFactory;
import com.tripee.backend.entity.city.QCityEntity;
import com.tripee.backend.entity.city.QCityRevisionEntity;
import com.tripee.backend.entity.city.QCountryEntity;
import com.tripee.backend.repository.city.CityListRepository;
import com.tripee.backend.service.city.CitySummary;
import com.tripee.backend.service.city.CityVisibility;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 도시와 국가, 표시할 리비전을 조인해 공개 목록의 요약 정보를 구성함. */
@Repository
@Profile("postgres")
@Transactional(readOnly = true)
public class QuerydslCityListRepository implements CityListRepository {
  private final JPAQueryFactory queries;

  /**
   * 공개 지도와 검색에 공통으로 사용할 도시 요약 조회를 준비함.
   *
   * @param queries 도시 및 관련 엔티티의 조회 조건을 조합할 쿼리 팩토리
   */
  public QuerydslCityListRepository(JPAQueryFactory queries) { this.queries = queries; }

  /**
   * 게시본이 없을 때만 초안을 참조하며 한영 이름과 좌표가 모두 있는 도시를 ID 순으로 조회함.
   *
   * @param countryCode 필터링할 국가 코드. 전체 국가를 조회할 때는 {@code null}
   * @return 지도에 표시 가능한 도시 요약을 도시 ID 오름차순으로 담은 목록
   */
  @Override
  public List<CitySummary> list(String countryCode) {
    QCityEntity c = QCityEntity.cityEntity;
    QCountryEntity k = QCountryEntity.countryEntity;
    // 준비 중인 도시도 게시본이 있으면 그 버전만 선택해 미공개 초안의 이름과 위치가 노출되지 않도록 함.
    QCityRevisionEntity r = QCityRevisionEntity.cityRevisionEntity;
    // 스칼라 투영으로 JDBC 변경 이후에도 영속성 컨텍스트의 이전 엔티티를 재사용하지 않음.
    return queries.select(c.id, c.visibility, k.id, k.code, k.nameKo, k.nameEn,
            r.nameKo, r.nameEn, r.latitude, r.longitude)
        .from(c).join(k).on(k.id.eq(c.countryId))
        .join(r).on(r.id.eq(c.publishedRevisionId.coalesce(c.draftRevisionId)))
        .where(c.visibility.in("PUBLIC", "PREPARING"), countryCode == null ? null : k.code.eq(countryCode),
            r.nameKo.isNotNull(), r.nameEn.isNotNull(), r.latitude.isNotNull(), r.longitude.isNotNull())
        .orderBy(c.id.asc()).fetch().stream().map(row -> new CitySummary(row.get(c.id).toString(),
            new CitySummary.Country(row.get(k.id).toString(), row.get(k.code), row.get(k.nameKo), row.get(k.nameEn)),
            row.get(r.nameKo), row.get(r.nameEn), new CitySummary.Coordinates(row.get(r.latitude), row.get(r.longitude)),
            CityVisibility.valueOf(row.get(c.visibility)))).toList();
  }
}
