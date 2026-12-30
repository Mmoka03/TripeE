package com.tripee.backend;

import com.tripee.backend.admin.PublicationFixtures;
import com.tripee.backend.model.admin.CityModels.City;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.AuditRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository;
import com.tripee.backend.service.admin.AdminCityService;
import com.tripee.backend.service.admin.DraftService;
import com.tripee.backend.service.admin.EditLockService;
import com.tripee.backend.service.admin.PhotoService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 도시를 숨기거나 준비 중으로 전환하는 도중 실패해도 사용자에게 보이는 정보와 관리자 기록이 일치해야 함.
 * 상태 변경 실패와 재시도가 미게시 초안, 공개 API 응답과 사진 증빙에 미치는 영향을 검증함.
 *
 * @see "docs/backend/api-v1.md §5 관리자 API 목록"
 */
@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfSystemProperty(named = "tripee.testcontainers", matches = "true")
class CityVisibilityRollbackPostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityService admin;
  @Autowired AdminCityRepository cities;
  @Autowired AuditRepository audit;
  @Autowired DraftService drafts;
  @Autowired EditLockService locks;
  @Autowired PhotoService photos;
  @Autowired PhotoRightsRepository rights;
  @Autowired SourceRepository sources;
  @Autowired ObjectMapper json;
  @Autowired MockMvc mvc;
  @TempDir static Path storage;

  private final MockHttpSession session = PublicationFixtures.editor();
  private long city;
  private String lease;

  /**
   * 게시된 사진과 초안에 연결된 사진의 접근 권한을 같은 임시 저장소에서 검사하도록 설정함.
   *
   * @param registry 사진 저장 경로를 주입할 테스트 환경
   */
  @DynamicPropertySource
  static void photoDirectory(DynamicPropertyRegistry registry) {
    registry.add("tripee.photos.directory", storage::toString);
  }

  /** 실패 후에도 남아 있을 수 있는 테스트 세션의 편집권을 반납함. */
  @AfterEach
  void releaseLease() {
    locks.releaseSession(session);
  }

  /**
   * 네 가지 상태 전환에서 감사 기록에 실패하면 이전 상태와 노출 범위가 유지되어야 함.
   * 같은 버전으로 재시도하면 지정한 감사 이력이 한 건 추가되고 미게시 초안은 그대로 남아야 함.
   *
   * @param from 실패를 주입하기 직전의 공개 상태
   * @param to 재시도에 성공하면 도달할 상태
   * @param action 쓰기 실패를 유도하고 재시도 후 한 건만 남아야 하는 감사 작업 코드
   */
  @ParameterizedTest
  @CsvSource({
      "PUBLIC, HIDDEN, UNPUBLISH",
      "PUBLIC, PREPARING, SET_VISIBILITY",
      "HIDDEN, PREPARING, SET_VISIBILITY",
      "PREPARING, HIDDEN, SET_VISIBILITY"
  })
  void failedAuditPreservesVisibilityAndPhotoExposureUntilRetry(String from, String to, String action)
      throws Exception {
    PhotoRightsRepository.Asset photo = publishAndStartDraft();
    long photoId = Long.parseLong(photo.id());
    String id = Long.toString(city);
    Versioned<JsonNode> draft = drafts.find(city, 1, lease, session);
    assertThat(draft.value().get("tagline").asString()).isEqualTo("미게시 문안");
    if (!from.equals("PUBLIC")) {
      admin.changeVisibility(id, from, lease, admin.find(id).version(), 1, session);
    }
    Versioned<City> before = admin.find(id);
    assertThat(before.value().visibility()).isEqualTo(from);
    List<JsonNode> events = audit.list(city, null, 20);
    List<PhotoRightsRepository.Evidence> evidence = rights.evidence(city, photoId);
    assertThat(evidence).hasSize(1);
    assertThat(evidence.getFirst().lastPublicEndAt() == null).isEqualTo(from.equals("PUBLIC"));
    JsonNode publicResponse = checkAccess(from, photo);

    PostgresFailureGuard.rejectAudit(city, action,
        () -> admin.changeVisibility(id, to, lease, before.version(), 1, session));

    assertThat(admin.find(id)).isEqualTo(before);
    assertThat(drafts.find(city, 1, lease, session)).isEqualTo(draft);
    assertThat(audit.list(city, null, 20)).isEqualTo(events);
    assertThat(rights.evidence(city, photoId)).isEqualTo(evidence);
    assertThat(checkAccess(from, photo)).isEqualTo(publicResponse);

    Versioned<City> changed = admin.changeVisibility(id, to, lease, before.version(), 1, session);
    assertThat(changed.value().visibility()).isEqualTo(to);
    assertThat(changed.version()).isNotEqualTo(before.version());
    assertThat(changed.value().publishedRevisionId()).isEqualTo(before.value().publishedRevisionId());
    assertThat(changed.value().publishedSafetyRevisionId()).isEqualTo(before.value().publishedSafetyRevisionId());
    assertThat(drafts.find(city, 1, lease, session)).isEqualTo(draft);
    checkAccess(to, photo);
    List<PhotoRightsRepository.Evidence> after = rights.evidence(city, photoId);
    // 이미 노출이 끝난 사진은 비공개와 준비 중 사이를 전환해도 증빙 보존 기산일이 바뀌지 않아야 함.
    if (from.equals("PUBLIC")) {
      assertThat(after).singleElement().satisfies(proof -> {
        assertThat(proof).usingRecursiveComparison().ignoringFields("lastPublicEndAt").isEqualTo(evidence.getFirst());
        assertThat(proof.lastPublicEndAt()).isNotNull();
      });
    } else {
      assertThat(after).isEqualTo(evidence);
    }
    List<JsonNode> history = audit.list(city, null, 20);
    assertThat(history).hasSize(events.size() + 1);
    assertThat(history.subList(1, history.size())).isEqualTo(events);
    JsonNode event = audit.find(history.getFirst().get("id").asLong()).orElseThrow();
    assertThat(event.get("action").asString()).isEqualTo(action);
    assertThat(event.at("/beforeData/visibility").asString()).isEqualTo(from);
    assertThat(event.at("/afterData/visibility").asString()).isEqualTo(to);
  }

  /**
   * 공개 상태별로 도시 상세 응답과 두 크기의 사진 접근 권한을 확인함.
   * 롤백 전후의 상세 응답을 비교할 수 있도록 비공개 도시는 null, 나머지는 응답 본문을 반환함.
   *
   * @param visibility 공개 응답과 사진 접근 여부를 결정하는 도시 상태
   * @param photo 두 크기의 URL을 검사할 게시 사진
   * @return 조회한 도시 JSON 또는 비공개 상태일 때 {@code null}
   */
  private JsonNode checkAccess(String visibility, PhotoRightsRepository.Asset photo) throws Exception {
    ResultActions detail = mvc.perform(get("/api/v1/cities/" + city));
    if (visibility.equals("HIDDEN")) {
      detail.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CITY_NOT_FOUND"));
    } else {
      // 게시된 적이 있는 도시의 공개 요약은 준비 중에도 마지막 게시본에서 가져와야 함.
      detail.andExpect(status().isOk()).andExpect(jsonPath("$.visibility").value(visibility))
          .andExpect(jsonPath("$.nameKo").value("교토"))
          .andExpect(jsonPath("$.nameEn").value("Kyoto"))
          .andExpect(jsonPath("$.coordinates.latitude").value(35.0))
          .andExpect(jsonPath("$.coordinates.longitude").value(135.0));
      if (visibility.equals("PUBLIC")) {
        detail.andExpect(jsonPath("$.photos[0].assetId").value(photo.id()))
            .andExpect(jsonPath("$.tagline").value("게시 문안"));
      } else {
        detail.andExpect(jsonPath("$.photos").doesNotExist());
      }
    }
    for (String url : List.of(photo.imageUrl(), photo.largeImageUrl())) {
      mvc.perform(get(url)).andExpect(visibility.equals("PUBLIC") ? status().isOk() : status().isNotFound());
    }
    return visibility.equals("HIDDEN") ? null : json.readTree(detail.andReturn().getResponse().getContentAsByteArray());
  }

  /**
   * 이름, 좌표와 소개 문구를 구분해 상태 전환 시 미게시 정보가 노출되거나 사라지는지 확인함.
   *
   * @return 게시본과 초안에서 접근 여부를 비교할 사진
   */
  private PhotoRightsRepository.Asset publishAndStartDraft() throws IOException {
    city = cities.create(1, 1, null, null, null, null, null).cityId();
    lease = locks.acquire(city, 1, UUID.randomUUID(), session).leaseToken();
    PhotoRightsRepository.Asset photo = photos.upload(city, 1, lease, session, PublicationFixtures.png(1),
        PublicationFixtures.self(json, "A"), null);
    String source = sources.create("https://example.org/visibility-" + city, "출처", "공공기관",
        "GOVERNMENT", "WEBSITE", null).id();
    ObjectNode input = PublicationFixtures.draft(json, source, Long.parseLong(photo.id())).put("tagline", "게시 문안");
    Versioned<JsonNode> initial = drafts.find(city, 1, lease, session);
    JsonNode saved = drafts.replace(city, 1, lease, initial.version(), input, session).value();
    drafts.publish(city, 1, lease, PublicationFixtures.expectedVersion(json, saved), session);
    lease = locks.acquire(city, 1, UUID.randomUUID(), session).leaseToken();
    Versioned<JsonNode> copy = drafts.create(city, 1, lease, session);
    input.put("nameKo", "미게시 도시").put("nameEn", "Unpublished").put("tagline", "미게시 문안");
    input.putObject("coordinates").put("latitude", 36).put("longitude", 136);
    drafts.replace(city, 1, lease, copy.version(), input, session);
    return photo;
  }
}
