package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SafetySourceCheckRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** 같은 원문을 공유하는 안전정보의 예약 점검과 관리자 검토 대기 상태를 PostgreSQL에서 확인함. */
@Tag("postgres")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Transactional
class SafetySourceCheckPostgresTest extends PostgresIntegrationTestBase {
  @Autowired SafetySourceCheckRepository checks;
  @Autowired AdminCityRepository cities;
  @Autowired DraftRepository drafts;
  @Autowired SourceRepository sources;
  @Autowired ObjectMapper json;
  @Autowired JdbcClient jdbc;

  /** 같은 URL은 회차별로 한 번만 점검하고 원문 변경 후 내용이 같아도 검토 대기 상태를 유지하는지 확인함. */
  @Test
  void sharedUrlIsClaimedOncePerSlotAndChangesRemainPendingAfterAnotherCheck() {
    String url = "https://example.org/official/shared-check";
    SourceRepository.Source first = sources.create(url, "첫 등록", "기관", "GOVERNMENT", "WEBSITE", null);
    SourceRepository.Source other = sources.create(url, "두 번째 등록", "기관", "GOVERNMENT", "WEBSITE", null);
    OffsetDateTime slot = OffsetDateTime.parse("2026-12-04T00:00:00Z");
    assertThat(checks.claim(url, slot)).isEmpty();
    publishLinkedCity(first.id(), null);
    publishLinkedCity(other.id(), null);
    List<Long> ids = checks.claim(url, slot);
    assertThat(ids).containsExactlyInAnyOrder(Long.valueOf(first.id()), Long.valueOf(other.id()));
    assertThat(checks.claim(url, slot)).isEmpty();
    checks.record(ids, slot, "a".repeat(64));
    assertThat(checks.pending()).isEmpty();
    OffsetDateTime next = slot.plusHours(12);
    checks.record(checks.claim(url, next), next, "b".repeat(64));
    OffsetDateTime third = next.plusHours(12);
    checks.record(checks.claim(url, third), third, "b".repeat(64));
    checks.record(ids, slot, null);
    assertThat(checks.pending()).hasSize(2).allMatch(row -> row.outcome().equals("CHANGED") && row.cityId() != null);
    OffsetDateTime last = third.plusHours(12);
    checks.record(checks.claim(url, last), last, null);
    assertThat(checks.pending()).hasSize(2).allMatch(row -> row.outcome().equals("FAILED"));
  }

  /** 안전정보의 유효 기한이 지난 뒤 원문을 점검하면 관리자 검토 목록에 기한 도래 항목으로 표시되는지 확인함. */
  @Test
  void aScheduledCheckAfterTheDeadlineQueuesHumanReviewWithoutEndingTheItem() {
    String url = "https://example.org/official/expiry-check";
    SourceRepository.Source document = sources.create(url, "종료 시각 공지", "기관", "GOVERNMENT", "WEBSITE", null);
    OffsetDateTime deadline = OffsetDateTime.now().plusDays(1);
    publishLinkedCity(document.id(), deadline);
    OffsetDateTime slot = deadline.plusHours(1);
    List<Long> ids = checks.claim(url, slot);
    checks.record(ids, slot, "a".repeat(64));
    jdbc.sql("UPDATE safety_source_check SET checked_at=:slot WHERE source_document_id=:source")
        .param("slot",slot).param("source",Long.valueOf(document.id())).update();
    assertThat(checks.pending()).filteredOn(r -> r.sourceDocumentId().equals(document.id()))
        .singleElement().satisfies(row -> assertThat(row.outcome()).isEqualTo("DUE"));
  }

  /**
   * 출처 문서를 공개 안전정보에 연결하고 필요하면 점검 대상이 될 유효 기한을 지정함.
   *
   * @param sourceId 점검 대상 원문으로 연결할 등록 출처 ID
   * @param deadline 안전정보의 종료 시각으로, 기한 없는 자료는 {@code null}
   */
  private void publishLinkedCity(String sourceId, OffsetDateTime deadline) {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    JsonNode input = json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","assessment":"CAUTION","displayOrder":1,
         "sources":[{"sourceDocumentId":"%s","evidenceNote":"원문 대조","reviewAction":"CONFIRM"}]}]}
        """.formatted(sourceId));
    if (deadline != null) ((tools.jackson.databind.node.ObjectNode) input.at("/items/0")).put("effectiveUntil", deadline.toString());
    drafts.createPublishedSafety(city, 1, null, input);
  }
}
