package com.tripee.backend.city;

import com.tripee.backend.controller.city.*;
import com.tripee.backend.service.city.*;
import com.tripee.backend.repository.city.*;


import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/** PostgreSQL에서 도시 공개 상태와 리비전별 이름·좌표에 따라 지도에 표시할 도시를 선택하는지 확인함. */
@Tag("postgres")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
@Tag("repository")
class CityListPostgresTest extends com.tripee.backend.PostgresIntegrationTestBase {
  @Autowired CityListRepository cities;
  @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

  /** 표시 가능한 도시만 국가별로 조회하고 게시본이 있는 도시는 게시된 이름을 우선하는지 확인함. */
  @Test
  @Sql("/city-map-fixture.sql")
  void readsOnlyDisplayableMarkersAndPrefersPublishedNames() {
    assertThat(cities.list(null)).extracting(CitySummary::nameEn)
        .containsExactly("Kyoto", "Naples");
    assertThat(cities.list("JP")).extracting(CitySummary::id).containsExactly("1");
    assertThat(cities.list("IT")).extracting(CitySummary::visibility)
        .containsExactly(CityVisibility.PREPARING);
    assertThat(cities.list("CN")).isEmpty();
  }

  /** 게시본의 이름이나 좌표가 없으면 초안으로 대체하지 않고 공개 상태 변경을 다음 조회에 즉시 반영하는지 검증함. */
  @Test
  @Sql("/city-map-fixture.sql")
  void requiresCompleteSelectedRevisionAndImmediatelyReflectsJdbcVisibilityChanges() {
    // 공개본이 불완전해도 완전한 초안으로 우회해 노출하지 않음.
    jdbc.sql("update city_revision set name_ko=null where id=10").update();
    assertThat(cities.list("JP")).isEmpty();
    jdbc.sql("update city_revision set name_ko='교토', longitude=null where id=10").update();
    assertThat(cities.list("JP")).isEmpty();
    jdbc.sql("update city_revision set longitude=135.77 where id=10").update();
    assertThat(cities.list("JP")).extracting(CitySummary::nameEn).containsExactly("Kyoto");
    jdbc.sql("update city set visibility='HIDDEN' where id=1").update();
    assertThat(cities.list("JP")).isEmpty();
    jdbc.sql("update city set visibility='PREPARING' where id=1").update();
    assertThat(cities.list("JP")).extracting(CitySummary::nameEn).containsExactly("Kyoto");
    assertThat(cities.list("")).isEmpty();
    assertThat(cities.list("jp")).isEmpty();
  }
}
