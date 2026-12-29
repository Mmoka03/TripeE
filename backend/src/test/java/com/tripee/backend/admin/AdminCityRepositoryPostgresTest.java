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

@Tag("postgres")
@Tag("repository")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Transactional
class AdminCityRepositoryPostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityRepository cities;
  @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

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

  @Test
  void creationReturnsCityAndItsAssignedDraft() {
    var ids = cities.create(1, 1, "교토", "Kyoto", null, null, null);
    var city = cities.find(ids.cityId());
    assertThat(city.id()).isEqualTo(Long.toString(ids.cityId()));
    assertThat(city.draftRevisionId()).isEqualTo(Long.toString(ids.draftRevisionId()));
    assertThat(city.draftNameKo()).isEqualTo("교토");
    assertThat(city.draftNameEn()).isEqualTo("Kyoto");
    assertThat(jdbc.sql("SELECT city_id FROM city_revision WHERE id = :draft")
        .param("draft", ids.draftRevisionId()).query(Long.class).single()).isEqualTo(ids.cityId());
  }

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

  @Test
  void rejectsUnknownCountryBeforeCreatingCity() {
    assertThatThrownBy(() -> cities.create(Long.MAX_VALUE, 1, null, null, null, null, null))
        .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("VALIDATION_FAILED"));
  }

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
    assertThat(cities.find(blank).coordinates()).isNull();
    assertThat(cities.find(blank).publishedRevisionId()).isNull();
    assertThat(cities.hasDisplayableRevision(blank)).isFalse();
    assertThat(cities.hasDisplayableRevision(Long.MAX_VALUE)).isFalse();
    assertThatThrownBy(() -> cities.find(Long.MAX_VALUE)).isInstanceOfSatisfying(ApiException.class,
        error -> assertThat(error.code()).isEqualTo("CITY_NOT_FOUND"));
  }

  @Test
  void queriesSeeJdbcWritesImmediatelyAndUsePublishedNamesBeforeDraftNames() {
    var ids = cities.create(1, 1, "공개 이름", "Published name", "소개", BigDecimal.ZERO, BigDecimal.ZERO);
    assertThat(cities.hasDisplayableRevision(ids.cityId())).isTrue();
    var before = cities.find(ids.cityId());
    cities.changeVisibility(ids.cityId(), 1, "PREPARING", before);
    assertThat(cities.find(ids.cityId()).visibility()).isEqualTo("PREPARING");
    RepositoryFixtures.publish(jdbc, ids.cityId(), ids.draftRevisionId());
    long draft = jdbc.sql("""
        insert into city_revision(city_id, revision_no, name_ko, name_en, latitude, longitude, tagline, created_by, updated_by)
        values (:city, 2, '초안 이름', 'Draft name', 35, 135, '새 소개', 1, 1) returning id
        """).param("city", ids.cityId()).query(Long.class).single();
    jdbc.sql("update city set draft_revision_id=:draft where id=:city")
        .param("draft", draft).param("city", ids.cityId()).update();
    var city = cities.find(ids.cityId());
    assertThat(city.nameKo()).isEqualTo("공개 이름");
    assertThat(city.nameEn()).isEqualTo("Published name");
    assertThat(city.draftNameKo()).isEqualTo("초안 이름");
    assertThat(city.draftNameEn()).isEqualTo("Draft name");
    for (String query : java.util.List.of("공개 이", "PuBliSheD n", "초안 이", "dRaFt n", "이름")) {
      assertThat(cities.list(null, "PUBLIC", query, 10)).containsExactly(city);
    }
    assertThat(cities.list(null, "HIDDEN", "Draft name", 10)).isEmpty();
    assertThat(cities.list(ids.cityId(), "PUBLIC", "초안 이름", 10)).isEmpty();
    assertThat(cities.find(ids.cityId()).coordinates().latitude()).isEqualByComparingTo("0");
    assertThat(cities.list(null, "PUBLIC", "Published name", 10).getFirst().coordinates().longitude())
        .isEqualByComparingTo("0");
    assertThat(cities.currentRevisions(1)).filteredOn(r -> r.cityId() == ids.cityId())
        .extracting(AdminCityRepository.CurrentRevision::nameEn).containsExactly("Draft name", "Published name");
    assertThat(cities.currentRevisions(Long.MAX_VALUE)).isEmpty();
    RepositoryFixtures.publish(jdbc, ids.cityId(), draft);
    assertThat(cities.currentRevisions(1)).filteredOn(r -> r.cityId() == ids.cityId())
        .extracting(AdminCityRepository.CurrentRevision::nameEn).containsExactly("Draft name");
    assertThat(cities.find(ids.cityId()).coordinates().latitude()).isEqualByComparingTo("35");
    assertThat(cities.find(ids.cityId()).draftNameKo()).isNull();
    assertThat(cities.find(ids.cityId()).draftNameEn()).isNull();
    assertThat(cities.list(null, "PUBLIC", "Published name", 10)).isEmpty();
    assertThat(cities.list(null, "PUBLIC", "Draft name", 10)).extracting(City::id)
        .containsExactly(Long.toString(ids.cityId()));
    cities.changeVisibility(ids.cityId(), 1, "HIDDEN", cities.find(ids.cityId()));
    assertThat(cities.find(ids.cityId()).visibility()).isEqualTo("HIDDEN");
    assertThat(jdbc.sql("select action from audit_event where city_ref_id=:city order by id desc limit 1")
        .param("city", ids.cityId()).query(String.class).single()).isEqualTo("UNPUBLISH");
  }
}
