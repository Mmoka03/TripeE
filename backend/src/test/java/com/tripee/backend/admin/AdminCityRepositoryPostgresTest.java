package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.model.admin.CityModels.City;
import java.math.BigDecimal;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;

/** PostgreSQL에서 도시 생성과 검색, 공개 상태 변경 및 감사 이력 접근 권한을 검증함. */
@Tag("postgres")
@Tag("repository")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Transactional
class AdminCityRepositoryPostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityRepository cities;
  @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

  /** 애플리케이션 역할이 사진 저장 키와 근거 메모를 읽을 수 있고 감사 이력 수정과 삭제는 제한되는지 확인함. */
  @Test
  void applicationRoleCanReadStorageAndEvidenceButCannotChangeAuditHistory() {
    assertThat(jdbc.sql("""
        SELECT has_column_privilege('photo_asset', 'storage_key', 'SELECT')
           AND has_column_privilege('content_source', 'evidence_note', 'SELECT')
           AND has_column_privilege('safety_source', 'evidence_note', 'SELECT')
           AND NOT has_table_privilege('audit_event', 'UPDATE')
           AND NOT has_table_privilege('audit_event', 'DELETE')
        """).query(Boolean.class).single()).isTrue();
  }

  /** 도시 생성 시 함께 발급된 초안 ID가 해당 도시의 실제 리비전을 가리키는지 확인함. */
  @Test
  void creationReturnsCityAndItsAssignedDraft() {
    AdminCityRepository.CreatedCityIds ids = cities.create(1, 1, "교토", "Kyoto", null, null, null);
    City city = cities.find(ids.cityId());
    assertThat(city.id()).isEqualTo(Long.toString(ids.cityId()));
    assertThat(city.draftRevisionId()).isEqualTo(Long.toString(ids.draftRevisionId()));
    assertThat(jdbc.sql("SELECT city_id FROM city_revision WHERE id = :draft")
        .param("draft", ids.draftRevisionId()).query(Long.class).single()).isEqualTo(ids.cityId());
  }

  /** 공개 상태와 한영 검색어로 결과를 좁히고 커서 다음부터 도시 ID 내림차순으로 조회하는지 확인함. */
  @Test
  void filtersAndPaginatesCitiesByVisibilityAndLiteralSearch() {
    long first = cities.create(1, 1, "테스트 교토", "Test Kyoto Pagination", "여행", BigDecimal.valueOf(35), BigDecimal.valueOf(135)).cityId();
    long second = cities.create(1, 1, "테스트 오사카", "Test Osaka", "여행", BigDecimal.valueOf(34), BigDecimal.valueOf(135)).cityId();
    assertThat(cities.list(null, "HIDDEN", "테스트", 1)).extracting(City::id)
        .containsExactly(Long.toString(second), Long.toString(first));
    assertThat(cities.list(second, "HIDDEN", "테스트", 1)).extracting(City::id).containsExactly(Long.toString(first));
    assertThat(cities.list(null, "HIDDEN", "kyoto pagination", 10)).extracting(City::id).containsExactly(Long.toString(first));
    assertThat(cities.list(null, "PREPARING", "테스트", 10)).isEmpty();
    assertThat(cities.list(null, "HIDDEN", "%", 10)).isEmpty();
  }

  /** 등록되지 않은 국가에 도시를 생성하면 입력 검증 오류가 발생하는지 확인함. */
  @Test
  void rejectsUnknownCountryBeforeCreatingCity() {
    assertThatThrownBy(() -> cities.create(Long.MAX_VALUE, 1, null, null, null, null, null))
        .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("VALIDATION_FAILED"));
  }

  /** 검색 특수문자를 문자 그대로 처리하고 이름이 없는 도시도 국가명으로 찾을 수 있는지 확인함. */
  @Test
  void treatsSearchMetacharactersLiterallyAndIncludesCountriesWithNullNames() {
    long literal = cities.create(1, 1, "퍼센트", "100%_\\ Kyoto Literal", null, null, null).cityId();
    long blank = cities.create(1, 1, null, null, null, null, null).cityId();
    for (String query : java.util.List.of("%", "_", "\\", "100%_\\", "kYoTo LiTeRaL")) {
      assertThat(cities.list(null, "", query, 100)).extracting(City::id).containsExactly(Long.toString(literal));
    }
    assertThat(cities.list(null, "", "JAPAN", 100)).extracting(City::id)
        .contains(Long.toString(literal), Long.toString(blank));
    assertThat(cities.list(null, "", "일본", 100)).extracting(City::id).contains(Long.toString(blank));
    assertThat(cities.list(blank, "", "", 100)).extracting(City::id).doesNotContain(Long.toString(blank));
    assertThat(cities.find(blank).nameKo()).isNull();
    assertThat(cities.find(blank).publishedRevisionId()).isNull();
    assertThat(cities.hasDisplayableRevision(blank)).isFalse();
    assertThat(cities.hasDisplayableRevision(Long.MAX_VALUE)).isFalse();
    assertThatThrownBy(() -> cities.find(Long.MAX_VALUE)).isInstanceOfSatisfying(ApiException.class,
        error -> assertThat(error.code()).isEqualTo("CITY_NOT_FOUND"));
  }

  /** JDBC 변경이 조회에 즉시 반영되고 게시본 이름으로 검색되며 비공개 전환 이력이 남는지 확인함. */
  @Test
  void queriesSeeJdbcWritesImmediatelyAndUsePublishedNamesBeforeDraftNames() {
    AdminCityRepository.CreatedCityIds ids = cities.create(
        1, 1, "공개 이름", "Published name", "소개", BigDecimal.ZERO, BigDecimal.ZERO);
    assertThat(cities.hasDisplayableRevision(ids.cityId())).isTrue();
    City before = cities.find(ids.cityId());
    cities.changeVisibility(ids.cityId(), 1, "PREPARING", before);
    assertThat(cities.find(ids.cityId()).visibility()).isEqualTo("PREPARING");
    RepositoryFixtures.publish(jdbc, ids.cityId(), ids.draftRevisionId());
    long draft = jdbc.sql("""
        insert into city_revision(city_id, revision_no, name_ko, name_en, created_by, updated_by)
        values (:city, 2, '초안 이름', 'Draft name', 1, 1) returning id
        """).param("city", ids.cityId()).query(Long.class).single();
    jdbc.sql("update city set draft_revision_id=:draft where id=:city")
        .param("draft", draft).param("city", ids.cityId()).update();
    assertThat(cities.find(ids.cityId()).nameEn()).isEqualTo("Published name");
    assertThat(cities.list(null, "PUBLIC", "Draft name", 10)).isEmpty();
    assertThat(cities.list(null, "PUBLIC", "Published name", 10)).extracting(City::id)
        .containsExactly(Long.toString(ids.cityId()));
    cities.changeVisibility(ids.cityId(), 1, "HIDDEN", cities.find(ids.cityId()));
    assertThat(cities.find(ids.cityId()).visibility()).isEqualTo("HIDDEN");
    assertThat(jdbc.sql("select action from audit_event where city_ref_id=:city order by id desc limit 1")
        .param("city", ids.cityId()).query(String.class).single()).isEqualTo("UNPUBLISH");
  }
}
