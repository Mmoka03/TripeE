package com.tripee.backend.city;

import com.tripee.backend.controller.city.*;
import com.tripee.backend.service.city.*;
import com.tripee.backend.repository.city.*;


import com.tripee.backend.common.exception.ApiException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("postgres")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
@Sql("/city-detail-fixture.sql")
@Tag("integration")
class CityDetailPostgresTest extends com.tripee.backend.PostgresIntegrationTestBase {
  @Autowired CityDetailService cities;
  @Autowired JdbcClient jdbc;

  @Test
  void returnsOnlyThePublishedContentAndCurrentSafetyRevision() {
    JsonNode detail = cities.find(1).orElseThrow();
    assertThat(detail.get("countrySafety").isNull()).isTrue();
    assertThat(detail.get("nameKo").asString()).isEqualTo("교토");
    assertThat(detail.get("publishedAt").asString()).isEqualTo("2026-11-18T00:00:00.000000Z");
    assertThat(detail.at("/tags/0/code").asString()).isEqualTo("NATURE");
    assertThat(detail.at("/photos/0/imageUrl").asString()).isEqualTo("/api/v1/media/photo-assets/9007199254740993");
    assertThat(detail.at("/photos/0/assetId").isString()).isTrue();
    assertThat(detail.get("experiences").size()).isEqualTo(3);
    assertThat(detail.at("/experiences/0/illustrationCode").asString()).isEqualTo("MARKET");
    assertThat(detail.at("/experiences/1/illustrationCode").isNull()).isTrue();
    assertThat(detail.at("/experiences/2/illustrationCode").asString()).isEqualTo("MARKET");
    assertThat(detail.at("/arrival/0").has("illustrationCode")).isFalse();
    assertThat(detail.at("/experiences/2/title").asString()).isEqualTo("경험 3");
    assertThat(detail.at("/experiences/0/sources").size()).isEqualTo(1);
    assertThat(detail.at("/experiences/0/sources/0/title").asString()).isEqualTo("확인한 출처");
    assertThat(detail.at("/arrival/0/title").asString()).isEqualTo("도착");
    assertThat(detail.at("/visitPeriods/0/title").asString()).isEqualTo("계절");
    assertThat(detail.at("/localTransport/0/title").asString()).isEqualTo("이동");
    assertThat(detail.get("considerations").size()).isZero();
    assertThat(detail.at("/safety/revisionId").asString()).isEqualTo("21");
    assertThat(detail.at("/safety/items/0/temporalStatus").asString()).isEqualTo("EXPIRED");
    assertThat(detail.at("/safety/items/1/temporalStatus").asString()).isEqualTo("CURRENT");
    assertThat(detail.at("/safety/items/2/temporalStatus").asString()).isEqualTo("UPCOMING");
    assertThat(detail.at("/safety/items/0/sources/0/sourceDocumentId").asString()).isEqualTo("1");
  }

  @Test
  void countryBulletinUsesTheNewestPublishedVersionAndDoesNotExposeEndedItemsOrPrivateEvidence() {
    jdbc.sql("""
        INSERT INTO pg_temp.safety_revision VALUES
          (30,'CHECKED',CURRENT_TIMESTAMP,9), (31,'CHECKED',CURRENT_TIMESTAMP,9), (32,'CHECKED',NULL,9)
        """).update();
    jdbc.sql("UPDATE pg_temp.safety_item SET reliability_status='ENDED' WHERE id=1").update();
    jdbc.sql("UPDATE pg_temp.safety_item SET safety_revision_id=31, reliability_status='CONFLICT', conflict_summary='출처 간 지역 차이' WHERE id=2").update();
    JsonNode detail = cities.find(1).orElseThrow();
    assertThat(detail.at("/safety/items").size()).isEqualTo(1);
    assertThat(detail.at("/countrySafety/revisionId").asString()).isEqualTo("31");
    JsonNode bulletin = detail.at("/countrySafety/items/0");
    assertThat(bulletin.path("reliabilityStatus").asString()).isEqualTo("CONFLICT");
    assertThat(bulletin.path("conflictSummary").asString()).isEqualTo("출처 간 지역 차이");
    assertThat(bulletin.has("exceptionReason")).isFalse();
    assertThat(bulletin.at("/sources/0").propertyNames()).doesNotContain("evidenceNote","evidenceExcerpt","checkedBy");
    assertThat(cities.find(2).orElseThrow().has("countrySafety")).isFalse();
    assertThat(cities.find(3)).isEmpty();
    jdbc.sql("INSERT INTO pg_temp.country VALUES (10,'KR','대한민국','South Korea')").update();
    jdbc.sql("INSERT INTO pg_temp.city VALUES (5,10,'PUBLIC',10,NULL,21)").update();
    assertThat(cities.find(5).orElseThrow().get("countrySafety").isNull()).isTrue();
  }

  @Test
  void failedSourceCheckShowsRecheckingWithoutMovingTheHumanConfirmationDate() {
    jdbc.sql("UPDATE pg_temp.safety_source SET checked_at='2025-01-02T00:00:00Z' WHERE safety_item_id=1").update();
    jdbc.sql("UPDATE pg_temp.safety_item SET reliability_status='CONFLICT' WHERE id=3").update();
    jdbc.sql("INSERT INTO pg_temp.safety_source_check VALUES (1,'FAILED',CURRENT_TIMESTAMP)").update();
    JsonNode detail = cities.find(1).orElseThrow();
    assertThat(detail.at("/safety/items/0/reliabilityStatus").asString()).isEqualTo("RECHECKING");
    assertThat(detail.at("/safety/items/0/sources/0/checkedAt").asString()).isEqualTo("2025-01-02T00:00:00.000000Z");
    assertThat(detail.at("/safety/items/2/reliabilityStatus").asString()).isEqualTo("CONFLICT");
    jdbc.sql("UPDATE pg_temp.safety_source_check SET checked_at='2025-01-01T00:00:00Z'").update();
    assertThat(cities.find(1).orElseThrow().at("/safety/items/0/reliabilityStatus").asString()).isEqualTo("ACTIVE");
    jdbc.sql("UPDATE pg_temp.safety_source_check SET outcome='CHANGED'").update();
    assertThat(cities.find(1).orElseThrow().at("/safety/items/0/reliabilityStatus").asString()).isEqualTo("ACTIVE");
  }

  @Test
  void preparingOnlyExposesMarkerAndMessageWhileHiddenAndDeletedCitiesAreAbsent() {
    JsonNode detail = cities.find(2).orElseThrow();
    assertThat(detail.propertyNames()).containsExactlyInAnyOrder(
        "id", "country", "nameKo", "nameEn", "coordinates", "visibility", "message");
    assertThat(detail.get("message").asString()).isEqualTo("도시 정보를 준비 중이에요.");
    assertThat(cities.find(3)).isEmpty();
    assertThat(cities.find(4)).isEmpty();
  }

  @Test
  void incompletePublishedDataDoesNotProduceAPublicResponse() {
    jdbc.sql("DELETE FROM pg_temp.content_source WHERE content_item_id = 7").update();
    assertThatThrownBy(() -> cities.find(1)).isInstanceOf(ApiException.class);
  }
}
