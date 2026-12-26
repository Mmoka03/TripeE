package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SafetySourceCheckRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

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

  @Test
  void sharedUrlIsClaimedOncePerSlotAndChangesRemainPendingAfterAnotherCheck() {
    var url = "https://example.org/official/shared-check";
    var first = sources.create(url, "첫 등록", "기관", "GOVERNMENT", "WEBSITE", null);
    var other = sources.create(url, "두 번째 등록", "기관", "GOVERNMENT", "WEBSITE", null);
    var slot = OffsetDateTime.parse("2026-12-04T00:00:00Z");
    assertThat(checks.claim(url, slot)).isEmpty();
    publishLinkedCity(first.id(), null);
    publishLinkedCity(other.id(), null);
    var ids = checks.claim(url, slot);
    assertThat(ids).containsExactlyInAnyOrder(Long.valueOf(first.id()), Long.valueOf(other.id()));
    assertThat(checks.claim(url, slot)).isEmpty();
    checks.record(ids, slot, "a".repeat(64));
    assertThat(checks.pending()).isEmpty();
    var next = slot.plusHours(12);
    checks.record(checks.claim(url, next), next, "b".repeat(64));
    var third = next.plusHours(12);
    checks.record(checks.claim(url, third), third, "b".repeat(64));
    checks.record(ids, slot, null);
    assertThat(checks.pending()).hasSize(2).allMatch(row -> row.outcome().equals("CHANGED") && row.cityId() != null
        && row.cityName().equals("이름 미등록"));
    var last = third.plusHours(12);
    checks.record(checks.claim(url, last), last, null);
    assertThat(checks.pending()).hasSize(2).allMatch(row -> row.outcome().equals("FAILED"));
  }

  @Test
  void aScheduledCheckAfterTheDeadlineQueuesHumanReviewWithoutEndingTheItem() {
    var url = "https://example.org/official/expiry-check";
    var document = sources.create(url, "종료 시각 공지", "기관", "GOVERNMENT", "WEBSITE", null);
    var deadline = OffsetDateTime.now().plusDays(1);
    publishLinkedCity(document.id(), deadline);
    var slot = deadline.plusHours(1);
    var ids = checks.claim(url, slot);
    checks.record(ids, slot, "a".repeat(64));
    jdbc.sql("UPDATE safety_source_check SET checked_at=:slot WHERE source_document_id=:source")
        .param("slot",slot).param("source",Long.valueOf(document.id())).update();
    assertThat(checks.pending()).filteredOn(r -> r.sourceDocumentId().equals(document.id()))
        .singleElement().satisfies(row -> assertThat(row.outcome()).isEqualTo("DUE"));
  }

  private void publishLinkedCity(String sourceId, OffsetDateTime deadline) {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    var input = json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","assessment":"CAUTION","displayOrder":1,
         "sources":[{"sourceDocumentId":"%s","evidenceNote":"원문 대조","reviewAction":"CONFIRM"}]}]}
        """.formatted(sourceId));
    if (deadline != null) ((tools.jackson.databind.node.ObjectNode) input.at("/items/0")).put("effectiveUntil", deadline.toString());
    drafts.createPublishedSafety(city, 1, null, input);
  }
}
