package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.AuditRepository;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SafetyRepository;
import com.tripee.backend.service.admin.AdminSession;
import com.tripee.backend.service.admin.EditLockService;
import com.tripee.backend.service.admin.SafetyService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("postgres")
@Tag("repository")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Transactional
class AuditRepositoryPostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityRepository cities;
  @Autowired AuditRepository audit;
  @Autowired JdbcClient jdbc;
  @Autowired DraftRepository drafts;
  @Autowired SafetyRepository safety;
  @Autowired SafetyService safetyService;
  @Autowired ObjectMapper json;
  @Autowired TransactionTemplate transactions;
  @Autowired EditLockService locks;

  @Test
  void filtersPaginatesAndPreservesNullReferencesAndJsonTypes() {
    AdminCityRepository.CreatedCityIds ids = cities.create(1, 1, null, null, null, null, null);
    long first = Long.parseLong(audit.list(ids.cityId(), null, 1).getFirst().get("id").asString());
    long second = jdbc.sql("""
        insert into audit_event(actor_id,city_ref_id,safety_revision_ref_id,action,after_data)
        values (2,:city,9007199254740993,'SAFETY_PUBLISH',
          '{"text":"한글","number":3,"enabled":true,"nullable":null,"items":[1,2]}'::jsonb) returning id
        """).param("city", ids.cityId()).query(Long.class).single();
    List<JsonNode> latest = audit.list(ids.cityId(), null, 1);
    assertThat(latest).hasSize(1);
    assertThat(latest.getFirst().get("id").asString()).isEqualTo(Long.toString(second));
    assertThat(latest.getFirst().has("afterData")).isFalse();
    assertThat(latest.getFirst().has("snapshotSchemaVersion")).isFalse();
    assertThat(audit.list(ids.cityId(), second, 10)).extracting(n -> n.get("id").asString())
        .containsExactly(Long.toString(first));
    assertThat(audit.list(null, second, 100)).extracting(n -> n.get("id").asString()).contains(Long.toString(first));
    assertThat(audit.list(Long.MAX_VALUE, null, 100)).isEmpty();
    assertThat(audit.list(ids.cityId(), first, 1)).isEmpty();
    JsonNode detail = audit.find(second).orElseThrow();
    assertThat(detail.at("/actor/id").asString()).isEqualTo("2");
    assertThat(detail.at("/actor/displayName").asString()).isEqualTo("B");
    assertThat(detail.get("revisionRefId").isNull()).isTrue();
    assertThat(detail.get("safetyRevisionRefId").asString()).isEqualTo("9007199254740993");
    assertThat(detail.get("beforeData").isNull()).isTrue();
    assertThat(detail.at("/afterData/text").asString()).isEqualTo("한글");
    assertThat(detail.at("/afterData/number").asInt()).isEqualTo(3);
    assertThat(detail.at("/afterData/enabled").asBoolean()).isTrue();
    assertThat(detail.at("/afterData/nullable").isNull()).isTrue();
    assertThat(detail.at("/afterData/items").size()).isEqualTo(2);
    assertThat(detail.get("snapshotSchemaVersion").asInt()).isEqualTo(1);
    assertThat(Instant.parse(detail.get("occurredAt").asString())).isNotNull();
    assertThat(audit.find(Long.MAX_VALUE)).isEmpty();
  }

  @Test
  void historicalPublicationSelectsLatestPublishSnapshotForExactCityAndRevision() {
    AdminCityRepository.CreatedCityIds ids = cities.create(1, 1, "교토", "Kyoto", "소개", BigDecimal.ZERO, BigDecimal.ZERO);
    assertThat(audit.historicalPublication(ids.cityId(), ids.draftRevisionId())).isEmpty();
    RepositoryFixtures.publish(jdbc, ids.cityId(), ids.draftRevisionId());
    assertThat(audit.historicalPublication(ids.cityId(), ids.draftRevisionId())).isEmpty();
    for (String marker : java.util.List.of("old", "latest")) {
      jdbc.sql("""
          insert into audit_event(actor_id,city_ref_id,revision_ref_id,action,after_data)
          values (1,:city,:revision,'PUBLISH',jsonb_build_object('marker',cast(:marker as text)))
          """).param("city", ids.cityId()).param("revision", ids.draftRevisionId()).param("marker", marker).update();
    }
    jdbc.sql("""
        insert into audit_event(actor_id,city_ref_id,revision_ref_id,action,before_data,after_data)
        values (1,:city,:revision,'UPDATE_DRAFT','{}','{"marker":"not a publication"}')
        """).param("city", ids.cityId()).param("revision", ids.draftRevisionId()).update();
    JsonNode history = audit.historicalPublication(ids.cityId(), ids.draftRevisionId()).orElseThrow();
    assertThat(history.at("/snapshot/marker").asString()).isEqualTo("latest");
    assertThat(history.get("revisionNo").asInt()).isEqualTo(1);
    assertThat(history.at("/publishedBy/id").asString()).isEqualTo("1");
    assertThat(Instant.parse(history.get("publishedAt").asString())).isNotNull();
    assertThat(audit.historicalPublication(Long.MAX_VALUE, ids.draftRevisionId())).isEmpty();
    assertThat(audit.historicalPublication(ids.cityId(), Long.MAX_VALUE)).isEmpty();
  }

  @Test
  void auditSurvivesPhysicalCityDeletionWithSnapshotIntact() {
    AdminCityRepository.CreatedCityIds ids = cities.create(1, 1, null, null, null, null, null);
    cities.delete(ids.cityId(), 1);
    JsonNode event = audit.list(ids.cityId(), null, 1).getFirst();
    JsonNode detail = audit.find(Long.parseLong(event.get("id").asString())).orElseThrow();
    assertThat(detail.get("action").asString()).isEqualTo("DELETE");
    assertThat(detail.get("afterData").isNull()).isTrue();
    assertThat(detail.at("/beforeData/city/id").asLong()).isEqualTo(ids.cityId());
    assertThat(detail.at("/beforeData/revisions").size()).isEqualTo(1);
    assertThat(audit.historicalPublication(ids.cityId(), ids.draftRevisionId())).isEmpty();
  }

  private MockHttpSession editor() {
    var session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("1", "A", Instant.now()));
    return session;
  }

  @Test
  void archivesActualFirstPublicationAndPreservesItAfterSafetyChangeAndDeletion() {
    AdminCityRepository.CreatedCityIds ids = cities.create(1, 1, "교토", "Kyoto", "소개", BigDecimal.ONE, BigDecimal.ONE);
    long city = ids.cityId();
    jdbc.sql("INSERT INTO revision_tag(revision_id,tag_id) SELECT :revision,id FROM tag WHERE code='HISTORY'")
        .param("revision", ids.draftRevisionId()).update();
    drafts.publish(city, 1, drafts.find(city).orElseThrow(), safety.current(city).orElseThrow());
    JsonNode published = safety.current(city).orElseThrow();
    JsonNode event = audit.list(city, null, 1).getFirst();
    long eventId = Long.parseLong(event.get("id").asString());
    JsonNode history = audit.historicalPublication(city, ids.draftRevisionId()).orElseThrow().get("snapshot");
    assertThat(history.get("safety")).isEqualTo(published);
    assertThat(history.at("/country/nameKo").asString()).isEqualTo("일본");
    assertThat(history.at("/tags/0/labelKo").asString()).isEqualTo("역사");
    assertThat(history.at("/tags/0/labelEn").asString()).isEqualTo("History");
    assertThat(history.get("schemaVersion").asInt()).isEqualTo(2);
    assertThat(audit.find(eventId).orElseThrow().get("snapshotSchemaVersion").asInt()).isEqualTo(2);
    safetyService.publish(city, 1, safetyService.current(city).version(),
        json.readTree("""
            {"reviewState":"UNVERIFIED","items":[]}
            """), editor());
    assertThat(safety.current(city).orElseThrow().get("revisionId")).isNotEqualTo(published.get("revisionId"));
    cities.delete(city, 1);
    assertThat(audit.find(eventId).orElseThrow().get("afterData")).isEqualTo(history);
  }

  @Test
  void independentSafetyRecordsGeneralRevisionAndRepublishRetainsItsOriginalAuthor() {
    AdminCityRepository.CreatedCityIds ids = cities.create(1, 1, "교토", "Kyoto", "소개", BigDecimal.ONE, BigDecimal.ONE);
    long city = ids.cityId();
    JsonNode safetyInput = json.readTree("""
        {"reviewState":"UNVERIFIED","items":[]}
        """);
    MockHttpSession session = editor();
    safetyService.publish(city, 1, safetyService.current(city).version(), safetyInput, session);
    assertThat(audit.list(city, null, 1).getFirst().get("revisionRefId").isNull()).isTrue();
    drafts.publish(city, 1, drafts.find(city).orElseThrow(), safety.current(city).orElseThrow());
    Versioned<JsonNode> updated = safetyService.publish(
        city, 1, safetyService.current(city).version(), safetyInput, session);
    JsonNode event = audit.list(city, null, 1).getFirst();
    assertThat(event.get("revisionRefId").asString()).isEqualTo(Long.toString(ids.draftRevisionId()));
    drafts.create(city, 2);
    long newId = drafts.publish(city, 2, drafts.find(city).orElseThrow(), updated.value());
    assertThat(audit.historicalPublication(city, newId).orElseThrow().at("/snapshot/safety")).isEqualTo(updated.value());
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  void failedPublicationAuditRollsBackCitySafetyAndLock() {
    long city = cities.create(1, 1, "교토", "Kyoto", "소개", BigDecimal.ONE, BigDecimal.ONE).cityId();
    MockHttpSession session = editor();
    locks.acquire(city, 1, java.util.UUID.randomUUID(), session);
    Optional<JsonNode> before = drafts.find(city);
    Optional<JsonNode> initial = safety.current(city);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
      jdbc.sql("""
          CREATE TEMP TABLE audit_event (LIKE tripee.audit_event INCLUDING DEFAULTS INCLUDING IDENTITY,
            CONSTRAINT reject_publication CHECK (action <> 'PUBLISH')) ON COMMIT DROP
          """).update();
      drafts.publish(city, 1, before.orElseThrow(), initial.orElseThrow());
    })).hasStackTraceContaining("reject_publication");
    assertThat(drafts.find(city)).isEqualTo(before);
    assertThat(safety.current(city)).isEqualTo(initial);
    assertThat(locks.view(city).isLocked()).isTrue();
    locks.releaseSession(session);
  }
}
