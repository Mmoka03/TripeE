package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.service.admin.PhotoCleanupService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 도시를 편집하는 사이 안전정보가 독립 게시된 상황에서 기존 입력을 보존하고 재검토를 거쳐 게시할 수 있어야 함.
 * 실제 DB와 임시 사진 저장소를 사용해 초안 저장부터 게시와 삭제까지 이어지는 API 응답을 검증함.
 *
 * @see "docs/backend/api-v1.md §7 안전정보 독립 게시와 재검토"
 */
@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest
@Import(ContractCaptureConfiguration.class)
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
class DraftWorkflowPostgresTest extends PostgresIntegrationTestBase {
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired PhotoCleanupService cleanup;
  private static final Path PHOTO_ROOT = createPhotoRoot();

  /**
   * 실제 사진 저장소와 격리된 디렉터리를 생성해 업로드와 파일 정리를 검증할 수 있게 함.
   *
   * @return 이 테스트 클래스에서 공유할 임시 저장 경로
   */
  private static Path createPhotoRoot() {
    try {
      return Files.createTempDirectory("tripee-photo-test-");
    } catch (IOException failure) {
      throw new IllegalStateException(failure);
    }
  }

  /**
   * 테스트 전용 임시 경로를 사진 저장 디렉터리로 등록함.
   *
   * @param registry 임시 사진 디렉터리를 등록할 Spring 테스트 환경
   */
  @DynamicPropertySource
  static void storage(DynamicPropertyRegistry registry) {
    registry.add("tripee.photos.directory", PHOTO_ROOT::toString);
  }

  /** 테스트가 끝나면 증빙 파일을 포함해 임시 사진 저장소를 하위 경로부터 정리함. */
  @AfterAll
  static void removeEmptyPhotoRoot() throws Exception {
    try (Stream<Path> files = Files.walk(PHOTO_ROOT)) {
      for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
    }
  }

  /** 국가 안전정보 게시에 인증과 CSRF, 국가 전역 범위와 최신 ETag가 필요하며 변경 전 공지도 조회되는지 확인함. */
  @Test
  @org.springframework.transaction.annotation.Transactional
  void countrySafetyRequiresEditorCsrfWholeCountryScopeAndCurrentVersionAndRetainsHistory() throws Exception {
    String path = "/api/v1/admin/countries/JP/safety";
    mvc.perform(get(path)).andExpect(status().isUnauthorized());
    MockHttpSession session = AdminTestSessions.authenticated("1", "A");
    MvcResult token = mvc.perform(get("/api/v1/admin/csrf").session(session)).andExpect(status().isOk()).andReturn();
    String csrf = json.readTree(token.getResponse().getContentAsByteArray()).get("token").asString();
    MvcResult original = mvc.perform(get(path).session(session)).andExpect(status().isOk()).andReturn();
    String base = original.getResponse().getHeader("ETag");

    MvcResult doc = mvc.perform(post("/api/v1/admin/source-documents").session(session).header("X-CSRF-TOKEN", csrf)
        .contentType(MediaType.APPLICATION_JSON).content("""
        {"url":"https://example.org/agency/notice","title":"전국 공지","publisher":"테스트 기관",
         "publisherType":"GOVERNMENT","channel":"SNS"}
        """)).andExpect(status().isCreated()).andReturn();
    String sourceId = json.readTree(doc.getResponse().getContentAsByteArray()).get("id").asString();
    String body = """
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","assessment":"CAUTION",
        "officialLevel":null,"scopeType":"COUNTRY_WIDE","originalScopeText":"일본 전역",
        "cityCoverage":"WHOLE_CITY","cityScopeNote":"일본 전체","title":"테스트 안내","body":"원문 확인",
        "displayOrder":1,"effectiveFrom":null,"effectiveUntil":null,"sources":[{"sourceDocumentId":"%s",
        "evidenceNote":"공식 계정에서 범위를 확인함","evidenceExcerpt":"원문 내부 대조","reviewAction":"CONFIRM"}]}]}
        """.formatted(sourceId);
    mvc.perform(put(path).session(session).header("If-Match", base)
        .contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
    MvcResult first = mvc.perform(put(path).session(session).header("X-CSRF-TOKEN", csrf).header("If-Match", base)
        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk()).andReturn();
    String firstId = json.readTree(first.getResponse().getContentAsByteArray()).get("revisionId").asString();
    String firstTag = first.getResponse().getHeader("ETag");
    MvcResult next = mvc.perform(put(path).session(session).header("X-CSRF-TOKEN", csrf).header("If-Match", firstTag)
        .contentType(MediaType.APPLICATION_JSON).content(body.replace("테스트 안내", "수정한 안내")))
        .andExpect(status().isOk()).andExpect(jsonPath("$.baseRevisionId").value(firstId)).andReturn();
    String currentTag = next.getResponse().getHeader("ETag");
    mvc.perform(get(path + "/revisions/" + firstId).session(session)).andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].title").value("테스트 안내"))
        .andExpect(jsonPath("$.items[0].sources[0].evidenceExcerpt").value("원문 내부 대조"));
    mvc.perform(put(path).session(session).header("X-CSRF-TOKEN", csrf).header("If-Match", firstTag)
        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isPreconditionFailed())
        .andExpect(jsonPath("$.code").value("SAFETY_VERSION_MISMATCH"));
    mvc.perform(put(path).session(session).header("X-CSRF-TOKEN", csrf).header("If-Match", currentTag)
        .contentType(MediaType.APPLICATION_JSON).content(body.replace("COUNTRY_WIDE", "CITY")))
        .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    mvc.perform(get(path).session(session)).andExpect(status().isOk()).andExpect(header().string("ETag", currentTag))
        .andExpect(jsonPath("$.items[0].title").value("수정한 안내"));
  }

  private static final String BASIC_DRAFT = """
        {"nameKo":"교토","nameEn":"Kyoto","coordinates":{"latitude":35,"longitude":135},
         "tagline":"여행","tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
        """;

  private MockHttpSession session;
  private String csrf;
  private String cityId;
  private String path;
  private String lease;

  /**
   * 최초 조회한 초안으로 조건부 저장과 이전 버전 충돌 요청을 구성하는 데 필요한 정보임.
   *
   * @param revisionId 서버가 발급한 초안의 리비전 ID
   * @param etag 해당 초안을 조회할 때 받은 조건부 저장용 ETag
   */
  private record DraftVersion(String revisionId, String etag) {
    /**
     * 저장을 거치기 전의 편집 버전을 기준으로 미리보기나 게시 조건을 구성함.
     *
     * @return 처음 발급받은 리비전 ID와 편집 버전 0을 담은 JSON 문자열
     */
    String initialExpectation() {
      return "{\"expectedRevisionId\":\"" + revisionId
          + "\",\"expectedEditVersion\":\"0\"}";
    }
  }

  /**
   * 사진을 초안에 연결하고 공개 상태에 따른 접근 여부를 확인할 때 사용하는 등록 결과임.
   *
   * @param id 사진 자산 ID
   * @param imageUrl 패널용 가공 사진의 조회 경로
   */
  private record Photo(String id, String imageUrl) {}

  /** 익명 사용자의 도시와 태그 조회 및 검색을 허용하고 관리자 세션 조회에는 인증을 요구하는지 확인함. */
  @Test
  void publicEndpointsAllowAnonymousReadsButAdminSessionRequiresLogin() throws Exception {
    mvc.perform(get("/api/v1/cities")).andExpect(status().isOk());
    mvc.perform(get("/api/v1/tags")).andExpect(status().isOk());
    mvc.perform(get("/api/v1/search").param("q", "교토")).andExpect(status().isOk());
    mvc.perform(get("/api/v1/cities").param("countryCode", "invalid")).andExpect(status().isBadRequest());
    mvc.perform(get("/api/v1/admin/session")).andExpect(status().isUnauthorized());
  }

  /** 일반 텍스트로 도시 생성 요청을 보내면 추적 ID를 포함한 415 오류를 반환하는지 확인함. */
  @Test
  void rejectsPlainTextCityCreationWithProblemDetails() throws Exception {
    signIn();
    mvc.perform(post("/api/v1/admin/cities").session(session).header("X-CSRF-TOKEN", csrf)
        .contentType(MediaType.TEXT_PLAIN).content("{}"))
        .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.type").value("about:blank"))
        .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE")).andExpect(jsonPath("$.traceId").isNotEmpty());
  }

  /** 다른 관리자 세션의 잠금 토큰으로 초안을 조회하면 소유권 충돌이 발생하는지 확인함. */
  @Test
  void rejectsLeaseTokenFromAnotherSession() throws Exception {
    startEditing();
    MockHttpSession sessionB = AdminTestSessions.authenticated("2", "B");
    mvc.perform(get(path + "/draft").session(sessionB).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EDIT_LOCK_NOT_OWNED"));
  }

  /** 사진만 올리고 메타데이터를 누락하면 추적 ID를 포함한 요청 형식 오류를 반환하는지 확인함. */
  @Test
  void rejectsUploadWithoutMetadata() throws Exception {
    startEditing();
    mvc.perform(multipart(path + "/photo-assets").file(pngFile()).session(session)
        .header("X-CSRF-TOKEN", csrf).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.type").value("about:blank"))
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST")).andExpect(jsonPath("$.traceId").isNotEmpty());
  }

  /** 이미지로 해석할 수 없는 바이트를 올리면 지원하지 않는 미디어 형식으로 거부하는지 확인함. */
  @Test
  void rejectsInvalidImageBytes() throws Exception {
    startEditing();
    var invalidFile = new MockMultipartFile("file", "bad.png", "image/png", new byte[]{0, 1, 2, 3});
    mvc.perform(multipart(path + "/photo-assets").file(invalidFile).file(photoMetadata())
        .session(session).header("X-CSRF-TOKEN", csrf).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isUnsupportedMediaType());
  }

  /** 프로토콜을 생략한 사진 출처 URL을 거부하고 메타데이터 내 오류 위치를 표시하는지 확인함. */
  @Test
  void rejectsSchemeRelativePhotoUrlWithMetadataPath() throws Exception {
    startEditing();
    MockMultipartFile metadata = photoMetadata("//example.org/image", "CC0");
    mvc.perform(multipart(path + "/photo-assets").file(pngFile()).file(metadata)
        .session(session).header("X-CSRF-TOKEN", csrf).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.violations[0].path").value("/metadata/sourceUrl"));
  }

  /** 출처 URL에서 프로토콜을 생략하고 제목도 잘못 입력하면 두 필드의 오류를 함께 알리는지 확인함. */
  @Test
  void rejectsSchemeRelativeSourceUrlWithOtherFieldViolations() throws Exception {
    signIn();
    mvc.perform(post("/api/v1/admin/source-documents").session(session).header("X-CSRF-TOKEN", csrf)
        .contentType(MediaType.APPLICATION_JSON).content("""
            {"url":"//example.org/source","title":" ","publisher":null}
            """))
        .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.violations[0].path").value("/url"))
        .andExpect(jsonPath("$.violations[1].path").value("/title"));
  }

  /** 사진의 라이선스 이름과 사용 근거가 모두 비어 있으면 사용 근거 필드에 검증 오류를 표시하는지 확인함. */
  @Test
  void rejectsMissingRightsEvidence() throws Exception {
    startEditing();
    MockMultipartFile uncheckedRights = photoMetadata("https://example.org/image", null);
    mvc.perform(multipart(path + "/photo-assets").file(pngFile()).file(uncheckedRights)
        .session(session).header("X-CSRF-TOKEN", csrf).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.violations[0].path").value("/metadata/usageNote"));
  }

  /** 미완성 초안의 미리보기에서 게시 불가를 알리고 실제 게시 요청에는 누락된 한글 이름을 표시하는지 확인함. */
  @Test
  void previewAndPublicationReportIncompleteDraft() throws Exception {
    startEditing();
    String initialExpected = initialDraft().initialExpectation();
    mvc.perform(post(path + "/draft/preview").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(initialExpected))
        .andExpect(status().isOk()).andExpect(jsonPath("$.canPublish").value(false));
    mvc.perform(post(path + "/draft/publications").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(initialExpected))
        .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PUBLICATION_NOT_READY"))
        .andExpect(jsonPath("$.violations[0].path").value("/nameKo"));
  }

  /** 이전 버전으로 게시, 폐기, 저장을 시도해도 최신 편집 버전과 도시 이름이 유지되는지 확인함. */
  @Test
  void rejectsStalePublicationDiscardAndSaveWithoutOverwritingDraft() throws Exception {
    startEditing();
    DraftVersion initial = initialDraft();
    saveFirstDraft(initial);
    mvc.perform(post(path + "/draft/publications").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(initial.initialExpectation()))
        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DRAFT_VERSION_MISMATCH"));
    mvc.perform(delete(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", initial.etag()))
        .andExpect(status().isPreconditionFailed());
    mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", initial.etag())
        .contentType(MediaType.APPLICATION_JSON).content(BASIC_DRAFT))
        .andExpect(status().isPreconditionFailed()).andExpect(jsonPath("$.code").value("RESOURCE_VERSION_MISMATCH"));
    mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andExpect(jsonPath("$.editVersion").value("1"))
        .andExpect(jsonPath("$.nameKo").value("교토"));
  }

  /** 초안 저장 요청에 If-Match가 없으면 사전 조건을 요구하는 428 응답을 받는지 확인함. */
  @Test
  void requiresIfMatchOnDraftSave() throws Exception {
    startEditing();
    mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(BASIC_DRAFT))
        .andExpect(status().isPreconditionRequired());
  }

  /** 미등록 태그가 포함되면 배열 내 위치를 알리고 저장 전 이름과 편집 버전, ETag를 보존하는지 확인함. */
  @Test
  void rollsBackUnknownTagWithoutOverwritingDraft() throws Exception {
    startEditing();
    DraftVersion initial = initialDraft();
    String currentEtag = saveFirstDraft(initial);
    String invalidTag = """
        {"nameKo":"덮어쓰기","nameEn":"Kyoto","coordinates":{"latitude":35,"longitude":135},
         "tagline":"여행","tagIds":["9223372036854775807"],"photos":[],"contentItems":[],"safetyDraft":null}
        """;
    mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", currentEtag)
        .contentType(MediaType.APPLICATION_JSON).content(invalidTag))
        .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.violations[0].path").value("/tagIds/0"));
    mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andExpect(header().string("ETag", currentEtag)).andExpect(jsonPath("$.editVersion").value("1"))
        .andExpect(jsonPath("$.nameKo").value("교토"));
  }

  /** 미등록 출처 오류를 초안 저장, 독립 게시와 재검토의 본문 구조에 맞게 표시하고 초안을 보존하는지 확인함. */
  @Test
  void reportsUnknownSafetySourceRelativeToEachRequestAndPreservesDraft() throws Exception {
    startEditing();
    DraftVersion initial = initialDraft();
    String currentEtag = saveFirstDraft(initial);
    String safetyEtag = initialSafetyEtag();
    String invalidSafety = """
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","assessment":"CAUTION",
         "officialLevel":null,"scopeType":"CITY","originalScopeText":"도시","cityCoverage":"WHOLE_CITY",
         "cityScopeNote":"전역","title":"제목","body":"본문","displayOrder":1,
         "effectiveFrom":null,"effectiveUntil":null,"sources":[{"sourceDocumentId":"9223372036854775807",
         "evidenceNote":"검수","reviewAction":"CONFIRM"}]}]}
        """;
    ObjectNode invalidSafetyDraft = (ObjectNode) json.readTree(BASIC_DRAFT);
    invalidSafetyDraft.set("safetyDraft", json.readTree(invalidSafety));
    mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", currentEtag)
        .contentType(MediaType.APPLICATION_JSON).content(invalidSafetyDraft.toString()))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.violations[0].path").value("/safetyDraft/items/0/sources/0/sourceDocumentId"));
    mvc.perform(put(path + "/safety").session(session).header("X-CSRF-TOKEN", csrf)
        .header("If-Match", safetyEtag).contentType(MediaType.APPLICATION_JSON).content(invalidSafety))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.violations[0].path").value("/items/0/sources/0/sourceDocumentId"));
    ObjectNode invalidSafetyReview = json.createObjectNode().put("expectedRevisionId", initial.revisionId())
        .put("expectedEditVersion", "1").putNull("reviewedPublicSafetyRevisionId");
    invalidSafetyReview.set("safety", json.readTree(invalidSafety));
    mvc.perform(post(path + "/draft/safety-reviews").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(invalidSafetyReview.toString()))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.violations[0].path").value("/safety/items/0/sources/0/sourceDocumentId"));
    mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andExpect(header().string("ETag", currentEtag))
        .andExpect(jsonPath("$.safetyDraft").isEmpty());
  }

  /** 항목 없이 부분 확인 상태로 안전정보를 게시하면 최초 ETag와 미게시 상태가 유지되는지 확인함. */
  @Test
  void failedSafetyPublicationPreservesOriginalVersion() throws Exception {
    startEditing();
    String safetyEtag = initialSafetyEtag();
    mvc.perform(put(path + "/safety").session(session).header("X-CSRF-TOKEN", csrf)
        .header("If-Match", safetyEtag).contentType(MediaType.APPLICATION_JSON)
        .content("{\"reviewState\":\"PARTIAL\",\"items\":[]}"))
        .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.violations[0].path").value("/items"));
    mvc.perform(get(path + "/safety").session(session)).andExpect(status().isOk())
        .andExpect(header().string("ETag", safetyEtag)).andExpect(jsonPath("$.revisionId").isEmpty());
  }

  /** 안전정보 게시 후 이전 ETag로 다시 게시하면 버전 불일치 오류를 받는지 확인함. */
  @Test
  void rejectsStaleSafetyPublication() throws Exception {
    startEditing();
    String safetyEtag = initialSafetyEtag();
    publishSafety(safetyEtag);
    mvc.perform(put(path + "/safety").session(session).header("X-CSRF-TOKEN", csrf)
        .header("If-Match", safetyEtag).contentType(MediaType.APPLICATION_JSON)
        .content("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}"))
        .andExpect(status().isPreconditionFailed()).andExpect(jsonPath("$.code").value("SAFETY_VERSION_MISMATCH"));
  }

  /** 안전정보가 처음 게시된 뒤 이전 기준으로 초안을 저장하면 두 버전을 알리고 도시명과 소개 문구를 보존하는지 확인함. */
  @Test
  void safetyConflictPreservesCurrentDraftAndReportsBothVersions() throws Exception {
    startEditing();
    DraftVersion initial = initialDraft();
    String currentEtag = saveFirstDraft(initial);
    String safetyRevision = publishSafety(initialSafetyEtag());
    String conflictingSafety = """
        {"nameKo":"롤백확인","nameEn":"Kyoto","coordinates":{"latitude":35,"longitude":135},
         "tagline":"변경","tagIds":[],"photos":[],"contentItems":[],
         "safetyDraft":{"reviewState":"UNVERIFIED","items":[]}}
        """;
    mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", currentEtag)
        .contentType(MediaType.APPLICATION_JSON).content(conflictingSafety))
        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SAFETY_CHANGED"))
        .andExpect(jsonPath("$.context.expectedSafetyRevisionId").hasJsonPath())
        .andExpect(jsonPath("$.context.expectedSafetyRevisionId").isEmpty())
        .andExpect(jsonPath("$.context.currentSafetyRevisionId").value(safetyRevision));
    mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andExpect(header().string("ETag", currentEtag))
        .andExpect(jsonPath("$.nameKo").value("교토")).andExpect(jsonPath("$.tagline").value("여행"));
  }

  /** 경험 추천 요청이 CSRF 검사나 AI 제공자 오류로 실패해도 초안 ETag가 바뀌지 않는지 확인함. */
  @Test
  void suggestionErrorsLeaveDraftUnchanged() throws Exception {
    startEditing();
    DraftVersion initial = initialDraft();
    String currentEtag = saveFirstDraft(initial);
    String sourceId = createSource();
    String aiRequest = "{\"expectedRevisionId\":\"" + initial.revisionId()
        + "\",\"expectedEditVersion\":\"1\",\"sources\":[{\"sourceDocumentId\":\"" + sourceId
        + "\",\"text\":\"검토할 자료\"}]}";
    mvc.perform(post(path + "/draft/experience-suggestions").session(session)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(aiRequest))
        .andExpect(status().isForbidden());
    mvc.perform(post(path + "/draft/experience-suggestions").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(aiRequest))
        .andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("AI_UPSTREAM_ERROR"));
    mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andExpect(header().string("ETag", currentEtag));
  }

  /** 사진이 포함된 도시를 게시한 뒤 사진 차단과 재공개, 도시 비공개와 초안 폐기를 거쳐 삭제 시 증빙만 남는지 확인함. */
  @Test
  void publishesCityThenHidesDiscardsAndDeletesWithPhotoCleanup() throws Exception {
    startEditing();
    Photo photo = uploadPhoto();
    String currentEtag = saveFirstDraft(initialDraft());
    String safetyRevision = publishSafety(initialSafetyEtag());
    String sourceId = createSource();
    mvc.perform(get("/api/v1/admin/source-documents/" + sourceId).session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.title").value("자료"));
    mvc.perform(get("/api/v1/admin/source-documents").session(session).param("q", "자료"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(sourceId));

    ObjectNode content = draftWithContent(sourceId);
    content.withArray("photos").addObject().put("photoAssetId", photo.id()).put("displayOrder", 1)
        .put("altText", "교토").putNull("caption");
    ObjectNode experience = (ObjectNode) content.at("/contentItems/0");
    experience.put("illustrationCode", "NOT_IN_CATALOG");
    mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", currentEtag)
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(content)))
        .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    experience.put("illustrationCode", "MARKET");
    String revisionId = saveContentAndKeepReviews(currentEtag, content).revisionId();
    reviewAndPublish(revisionId, safetyRevision);
    verifyPublication(revisionId, photo.imageUrl());
    String asset = path + "/photo-assets/" + photo.id();
    byte[] bytes = pngFile().getBytes();
    String proof = checkPhotoRights(session, csrf, path, asset, photo.imageUrl(), photoMetadata(), bytes);

    acquireLease();
    hideAndSetPreparing();
    discardNewDraft();
    deleteCityAndVerifyCleanup(asset, proof, bytes);
  }

  /** 확인 기록을 유지한 초안에 없는 출처를 연결하면 이름 변경도 반영되지 않고 ETag가 유지되는지 확인함. */
  @Test
  void invalidSourceAfterKeepingReviewsPreservesDraft() throws Exception {
    startEditing();
    String currentEtag = saveFirstDraft(initialDraft());
    ReviewedDraft saved = saveContentAndKeepReviews(currentEtag, draftWithContent(createSource()));
    ObjectNode resubmit = saved.input();
    ((ObjectNode) resubmit.get("contentItems").get(0).get("sources").get(0))
        .put("sourceDocumentId", "9223372036854775807");
    resubmit.put("nameKo", "저장되면 안 됨");
    mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", saved.etag())
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(resubmit)))
        .andExpect(status().isUnprocessableEntity());
    mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andExpect(header().string("ETag", saved.etag()))
        .andExpect(jsonPath("$.nameKo").value("교토"));
  }

  /** 테스트용 관리자 세션을 만들고 동일 세션에서 변경 요청용 CSRF 토큰을 받음. */
  private void signIn() throws Exception {
    session = AdminTestSessions.authenticated("1", "A");
    csrf = AdminTestSessions.csrfFor(mvc, json, session);
  }

  /** 관리자 세션에서 도시를 만들고 후속 요청에 필요한 도시 경로와 편집 잠금을 준비함. */
  private void startEditing() throws Exception {
    signIn();
    MvcResult created = mvc.perform(post("/api/v1/admin/cities").session(session).header("X-CSRF-TOKEN", csrf)
        .contentType(MediaType.APPLICATION_JSON).content("""
          {"countryId":"1","nameKo":null,"nameEn":null,"coordinates":null,"tagline":null}
          """)).andExpect(status().isCreated()).andReturn();
    cityId = json.readTree(created.getResponse().getContentAsByteArray()).at("/city/id").asString();
    path = "/api/v1/admin/cities/" + cityId;
    acquireLease();
  }

  /** 편집 잠금을 획득해 토큰을 보관하고 도시와 세션의 연결을 확인함. */
  private void acquireLease() throws Exception {
    MvcResult acquired = mvc.perform(post(path + "/edit-lock").session(session).header("X-CSRF-TOKEN", csrf)
        .contentType(MediaType.APPLICATION_JSON).content("""
          {"editorInstanceId":"8c460af2-46de-46fa-aae5-53c47710c2ce"}
          """)).andExpect(status().isCreated()).andReturn();
    lease = json.readTree(acquired.getResponse().getContentAsByteArray()).get("leaseToken").asString();
    assertThat(RepositoryFixtures.hasBinding(session, Long.parseLong(cityId))).isTrue();
  }

  /**
   * 실제 이미지 디코딩을 거치는 업로드용 최소 크기 PNG를 생성함.
   *
   * @return 한 픽셀짜리 PNG를 담은 파일 파트
   */
  private static MockMultipartFile pngFile() throws Exception {
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", bytes);
    return new MockMultipartFile("file", "test.png", "image/png", bytes.toByteArray());
  }

  /**
   * 정상 업로드에 사용할 기본 출처와 라이선스 정보를 구성함.
   *
   * @return 권리 확인을 마친 CC0 1.0 메타데이터 파트
   */
  private MockMultipartFile photoMetadata() {
    return photoMetadata("https://example.org/image", "CC0 1.0");
  }

  /**
   * 출처 주소나 라이선스 이름을 바꿔 사진 권리 검증 조건을 재현함.
   *
   * @param url 검증할 사진 출처 주소
   * @param licenseName CC0 공식 주소와 대조할 라이선스 이름
   * @return 사진 업로드에 넣을 JSON 메타데이터 파트
   */
  private MockMultipartFile photoMetadata(String url, String licenseName) {
    ObjectNode metadata = json.createObjectNode().put("sourceKind", "CC0").put("sourceUrl", url).putNull("creatorName")
        .put("licenseName", licenseName).put("licenseUrl", "https://creativecommons.org/publicdomain/zero/1.0/").putNull("usageNote").put("rightsConfirmed", true);
    return new MockMultipartFile("metadata", "", "application/json", json.writeValueAsBytes(metadata));
  }

  /**
   * 업로드한 사진의 권리 확인 시각을 검증하고 게시 전 이미지를 관리자만 볼 수 있는지 확인함.
   *
   * @return 초안에 연결할 자산 ID와 공개 상태를 확인할 이미지 경로
   */
  private Photo uploadPhoto() throws Exception {
    MvcResult uploaded = mvc.perform(multipart(path + "/photo-assets").file(pngFile()).file(photoMetadata())
        .session(session).header("X-CSRF-TOKEN", csrf).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isCreated()).andReturn();
    JsonNode asset = json.readTree(uploaded.getResponse().getContentAsByteArray());
    String imageUrl = asset.get("imageUrl").asString();
    String photoId = asset.get("id").asString();
    mvc.perform(get(path + "/photo-assets").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(photoId))
        .andExpect(jsonPath("$.items[0].rightsCheckedAt").isNotEmpty());
    mvc.perform(get(imageUrl)).andExpect(status().isNotFound());
    mvc.perform(get(imageUrl).session(session)).andExpect(status().isOk()).andExpect(content().contentType(MediaType.IMAGE_JPEG));
    return new Photo(photoId, imageUrl);
  }

  /**
   * 첫 변경 요청에 필요한 초안 ID와 ETag를 같은 조회 응답에서 읽음.
   *
   * @return 편집권을 가진 관리자가 조회한 초기 초안의 버전 정보
   */
  private DraftVersion initialDraft() throws Exception {
    MvcResult original = mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andReturn();
    String etag = original.getResponse().getHeader("ETag");
    JsonNode initialDraft = json.readTree(original.getResponse().getContentAsByteArray());
    return new DraftVersion(initialDraft.get("revisionId").asString(), etag);
  }

  /**
   * 기본 도시 정보를 처음 저장하고 편집 버전이 1로 바뀌는지 확인함.
   *
   * @param initial 저장 전 초안 ID와 ETag
   * @return 다음 수정 요청에 사용할 갱신된 초안 ETag
   */
  private String saveFirstDraft(DraftVersion initial) throws Exception {
    MvcResult saved = mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", initial.etag())
        .contentType(MediaType.APPLICATION_JSON).content(BASIC_DRAFT))
        .andExpect(status().isOk()).andExpect(jsonPath("$.nameKo").value("교토"))
        .andExpect(jsonPath("$.editVersion").value("1")).andReturn();
    assertThat(saved.getResponse().getHeader("ETag")).isNotEqualTo(initial.etag());
    return saved.getResponse().getHeader("ETag");
  }

  /**
   * 공개 안전정보가 아직 없는 상태에도 조건부 게시용 버전이 있는지 확인함.
   *
   * @return 최초 안전정보 게시의 {@code If-Match}에 사용할 ETag
   */
  private String initialSafetyEtag() throws Exception {
    MvcResult safety = mvc.perform(get(path + "/safety").session(session)).andExpect(status().isOk())
        .andExpect(jsonPath("$.revisionId").isEmpty()).andReturn();
    return safety.getResponse().getHeader("ETag");
  }

  /**
   * 안전정보가 일반 초안과 독립적으로 게시된 상황을 만듦.
   *
   * @param safetyEtag 직전 안전정보 조회에서 받은 조건부 게시용 ETag
   * @return 재검토 기준으로 사용할 새 안전정보 리비전 ID
   */
  private String publishSafety(String safetyEtag) throws Exception {
    MvcResult publishedSafety = mvc.perform(put(path + "/safety").session(session).header("X-CSRF-TOKEN", csrf)
        .header("If-Match", safetyEtag).contentType(MediaType.APPLICATION_JSON)
        .content("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.revisionId").isNotEmpty()).andReturn();
    return json.readTree(publishedSafety.getResponse().getContentAsByteArray()).get("revisionId").asString();
  }

  /**
   * 일반 콘텐츠의 근거로 참조할 테스트 문서를 관리자 API로 등록함.
   *
   * @return 새로 등록한 출처 문서 ID
   */
  private String createSource() throws Exception {
    MvcResult sourceResponse = mvc.perform(post("/api/v1/admin/source-documents").session(session)
        .header("X-CSRF-TOKEN", csrf).contentType(MediaType.APPLICATION_JSON)
        .content("{\"url\":\"https://example.org/source\",\"title\":\"자료\",\"publisher\":null}"))
        .andExpect(status().isCreated()).andReturn();
    return json.readTree(sourceResponse.getResponse().getContentAsByteArray()).get("id").asString();
  }

  /**
   * 출처 확인을 유지하며 다시 저장한 초안의 버전과 입력을 한 묶음으로 전달함.
   *
   * @param revisionId 초안의 리비전 ID
   * @param etag 두 번째 콘텐츠 저장 응답의 ETag
   * @param input 발급된 콘텐츠 ID와 기존 근거 유지 동작을 담은 재제출 본문
   */
  private record ReviewedDraft(String revisionId, String etag, ObjectNode input) {}

  /**
   * 게시 필수 콘텐츠 네 종류에 같은 출처를 연결하고 각각 근거 확인을 요청함.
   *
   * @param sourceId 각 항목에 연결할 등록 문서 ID
   * @return 기본 도시 정보와 콘텐츠를 합친 저장용 초안
   */
  private ObjectNode draftWithContent(String sourceId) {
    String itemTemplate = """
        {"id":null,"kind":"%s","title":"제목","body":"본문","displayOrder":1,"isSelected":true,
         "sources":[{"sourceDocumentId":"%s","evidenceNote":"확인","reviewAction":"CONFIRM"}]}
        """;
    ObjectNode content = (ObjectNode) json.readTree(BASIC_DRAFT);
    ArrayNode items = content.withArray("contentItems");
    for (String kind : List.of("EXPERIENCE", "VISIT_PERIOD", "ARRIVAL", "LOCAL_TRANSPORT")) {
      items.add(json.readTree(itemTemplate.formatted(kind, sourceId)));
    }
    return content;
  }

  /**
   * 발급된 콘텐츠 ID와 {@code KEEP}으로 다시 저장한 뒤 첫 출처에 확인 시각이 남아 있는지 확인함.
   *
   * @param currentEtag 기본 도시 정보를 저장한 후의 초안 ETag
   * @param content 신규 콘텐츠와 근거 확인 요청이 포함된 초안
   * @return 기존 근거를 유지하며 재저장한 초안의 ID, 새 ETag와 재제출 본문
   */
  private ReviewedDraft saveContentAndKeepReviews(String currentEtag, ObjectNode content) throws Exception {
    MvcResult readyResponse = mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", currentEtag)
        .contentType(MediaType.APPLICATION_JSON).content(content.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.editVersion").value("2")).andReturn();
    JsonNode draft = json.readTree(readyResponse.getResponse().getContentAsByteArray());
    // 종류별로 한 항목씩 저장했으므로 응답 순서가 달라도 종류를 기준으로 발급된 ID를 찾을 수 있음.
    ObjectNode resubmit = content.deepCopy();
    for (JsonNode inputItem : resubmit.get("contentItems")) {
      for (JsonNode savedItem : draft.get("contentItems")) {
        if (inputItem.get("kind").asString().equals(savedItem.get("kind").asString())) {
          ((ObjectNode) inputItem).set("id", savedItem.get("id"));
          ((ObjectNode) inputItem.get("sources").get(0)).put("reviewAction", "KEEP");
        }
      }
    }
    MvcResult updated = mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", readyResponse.getResponse().getHeader("ETag"))
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(resubmit)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.editVersion").value("3"))
        .andExpect(jsonPath("$.contentItems[0].sources[0].checkedAt").isNotEmpty()).andReturn();
    String updatedEtag = updated.getResponse().getHeader("ETag");
    return new ReviewedDraft(draft.get("revisionId").asString(), updatedEtag, resubmit);
  }

  /**
   * 최신 안전정보를 기준으로 초안을 재검토하고 갱신된 편집 버전으로 미리보기와 게시를 수행함.
   *
   * @param revisionId 미리보기와 게시에서 동일하게 사용할 초안 ID
   * @param safetyRevision 관리자가 재검토한 최신 공개 안전정보의 리비전 ID
   */
  private void reviewAndPublish(String revisionId, String safetyRevision) throws Exception {
    String review = "{\"expectedRevisionId\":\"" + revisionId
        + "\",\"expectedEditVersion\":\"3\",\"reviewedPublicSafetyRevisionId\":\"" + safetyRevision
        + "\",\"safety\":{\"reviewState\":\"UNVERIFIED\",\"items\":[]}}";
    mvc.perform(post(path + "/draft/safety-reviews").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(review))
        .andExpect(status().isOk()).andExpect(jsonPath("$.editVersion").value("4"))
        .andExpect(jsonPath("$.safetyDraft.reviewState").value("UNVERIFIED"));
    String expected = "{\"expectedRevisionId\":\"" + revisionId
        + "\",\"expectedEditVersion\":\"4\"}";
    mvc.perform(post(path + "/draft/preview").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(expected))
        .andExpect(status().isOk()).andExpect(jsonPath("$.canPublish").value(true));
    mvc.perform(post(path + "/draft/publications").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(expected))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.visibility").value("PUBLIC"))
        .andExpect(header().string("Location", path + "/revisions/" + revisionId));
  }

  /**
   * 게시 후 잠금 해제와 감사 스냅샷을 확인하고 공개 응답에 저장 키, 근거 메모와 확인자가 노출되지 않는지 검증함.
   *
   * @param revisionId 게시 이력과 대조할 일반 콘텐츠 리비전 ID
   * @param imageUrl 익명 사용자가 접근할 수 있어야 하는 사진 경로
   */
  private void verifyPublication(String revisionId, String imageUrl) throws Exception {
    assertThat(RepositoryFixtures.hasBinding(session, Long.parseLong(cityId))).isFalse();
    mvc.perform(get(path + "/revisions/" + revisionId).session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.cityId").value(cityId))
        .andExpect(jsonPath("$.snapshot.safety.publishedAt").isNotEmpty())
        .andExpect(jsonPath("$.snapshot.safety.publishedBy.id").value("1"))
        .andExpect(jsonPath("$.snapshot.country.nameKo").value("일본"));
    MvcResult events = mvc.perform(get("/api/v1/admin/audit-events").param("cityRefId", cityId).session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].action").value("PUBLISH")).andReturn();
    String eventId = json.readTree(events.getResponse().getContentAsByteArray()).at("/items/0/id").asString();
    mvc.perform(get("/api/v1/admin/audit-events/" + eventId).session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.action").value("PUBLISH"))
        .andExpect(jsonPath("$.snapshotSchemaVersion").value(2))
        .andExpect(jsonPath("$.afterData.schemaVersion").value(2));
    mvc.perform(get("/api/v1/cities/" + cityId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.experiences[0].illustrationCode").value("MARKET"))
        .andExpect(jsonPath("$.arrival[0].illustrationCode").doesNotHaveJsonPath())
        .andExpect(jsonPath("$.photos[0].imageUrl").value(imageUrl))
        .andExpect(jsonPath("$.experiences[0].sources[0].sourceDocumentId").isNotEmpty())
        .andExpect(jsonPath("$..storageKey").doesNotExist())
        .andExpect(jsonPath("$..evidenceNote").doesNotExist())
        .andExpect(jsonPath("$..checkedBy").doesNotExist());
    mvc.perform(get(imageUrl)).andExpect(status().isOk()).andExpect(content().contentType(MediaType.IMAGE_JPEG));
  }

  /** 게시한 도시를 비공개로 바꾼 뒤 준비 중으로 전환하고 각 단계의 감사 이벤트를 확인함. */
  private void hideAndSetPreparing() throws Exception {
    MvcResult publicCity = mvc.perform(get(path).session(session)).andExpect(status().isOk()).andReturn();
    MvcResult hidden = mvc.perform(patch(path).session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", publicCity.getResponse().getHeader("ETag"))
        .contentType(MediaType.APPLICATION_JSON).content("{\"visibility\":\"HIDDEN\"}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.visibility").value("HIDDEN")).andReturn();
    mvc.perform(get("/api/v1/cities/" + cityId)).andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/admin/audit-events").param("cityRefId", cityId).session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].action").value("UNPUBLISH"));
    mvc.perform(patch(path).session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", hidden.getResponse().getHeader("ETag"))
        .contentType(MediaType.APPLICATION_JSON).content("{\"visibility\":\"PREPARING\"}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.visibility").value("PREPARING"));
    mvc.perform(get("/api/v1/admin/audit-events").param("cityRefId", cityId).session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].action").value("SET_VISIBILITY"));
  }

  /** 새 초안의 편집 내용이 공개 도시명에 영향을 주지 않는지 확인한 뒤 초안을 폐기하고 재조회를 시도함. */
  private void discardNewDraft() throws Exception {
    MvcResult createdDraft = mvc.perform(post(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease)).andExpect(status().isCreated()).andReturn();
    mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andExpect(jsonPath("$.nameKo").value("교토"));
    MvcResult partial = mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", createdDraft.getResponse().getHeader("ETag"))
        .contentType(MediaType.APPLICATION_JSON).content("""
            {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,
             "tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
            """)).andExpect(status().isOk()).andReturn();
    mvc.perform(get("/api/v1/cities/" + cityId)).andExpect(status().isOk())
        .andExpect(jsonPath("$.nameKo").value("교토"));
    mvc.perform(delete(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", partial.getResponse().getHeader("ETag")))
        .andExpect(status().isNoContent());
    mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DRAFT_NOT_FOUND"));
  }

  /**
   * 도시 삭제 후 감사 이력과 사진 증빙은 조회할 수 있고 원본과 파생 파일은 정리되는지 확인함.
   *
   * @param asset 삭제 후 원본 조회와 폐기 보류 해제에 사용할 관리자 사진 경로
   * @param proof 삭제 후에도 보존된 증빙의 다운로드 경로
   * @param bytes 증빙 다운로드 결과와 대조할 원래 파일 내용
   */
  private void deleteCityAndVerifyCleanup(String asset, String proof, byte[] bytes) throws Exception {
    MvcResult city = mvc.perform(get(path).session(session)).andExpect(status().isOk()).andReturn();
    mvc.perform(delete(path).session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", city.getResponse().getHeader("ETag")))
        .andExpect(status().isNoContent());
    mvc.perform(get(path).session(session)).andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/admin/audit-events").param("cityRefId", cityId).session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].action").value("DELETE"));
    // 도시 삭제 후 정리 작업을 실행해 삭제 대상인 원본과 보존할 검수 증빙을 구분함.
    cleanup.cleanup();
    mvc.perform(get(asset + "/original").session(session)).andExpect(status().isNotFound());
    mvc.perform(get(proof).session(session)).andExpect(status().isOk()).andExpect(content().bytes(bytes));
    mvc.perform(put(asset + "/evidence/hold").session(session).header("X-CSRF-TOKEN", csrf)
        .contentType(MediaType.APPLICATION_JSON).content("{\"retentionHold\":false}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].retentionHold").value(false))
        .andExpect(jsonPath("$.items[0].lastPublicEndAt").isNotEmpty());
    try (Stream<Path> files = Files.walk(PHOTO_ROOT)) {
      assertThat(files.filter(java.nio.file.Files::isRegularFile)).singleElement()
          .satisfies(p -> assertThat(p.getParent()).isEqualTo(PHOTO_ROOT.resolve("evidence")));
    }
  }

  /**
   * 사진 권리 정보 변경과 긴급 차단, 재검수에 따른 공개 여부를 검증하고 보관한 증빙의 다운로드 주소를 반환함.
   *
   * @param session 사진 권리를 관리하는 로그인 세션
   * @param csrf 세션에 연결된 변경 요청용 CSRF 토큰
   * @param city 권리 관리 목록을 조회할 관리자 도시 경로
   * @param asset 해당 사진의 원본·검수·증빙 요청에 사용할 관리자 경로
   * @param image 차단 전후 접근을 확인할 공개 이미지 경로
   * @param metadata 기존 라이선스의 재검수에 사용할 메타데이터 파트
   * @param bytes 원본 다운로드 결과와 대조하고 증빙으로 첨부할 이미지 내용
   * @return 도시 삭제 후에도 접근 여부를 검증할 증빙 파일 경로
   */
  private String checkPhotoRights(MockHttpSession session, String csrf, String city, String asset, String image,
                                  MockMultipartFile metadata, byte[] bytes) throws Exception {
    mvc.perform(get(city + "/photo-assets/rights").session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].publiclyVisible").value(true))
        .andExpect(jsonPath("$.items[0].hasOriginal").value(true))
        .andExpect(jsonPath("$.items[0].originalKey").doesNotHaveJsonPath());
    mvc.perform(get(asset + "/original")).andExpect(status().isUnauthorized());
    mvc.perform(get(asset + "/original").session(session)).andExpect(status().isOk())
        .andExpect(header().string("Content-Disposition", "attachment")).andExpect(content().bytes(bytes));
    mvc.perform(post(asset + "/release").session(session).header("X-CSRF-TOKEN", csrf))
        .andExpect(status().is(428)).andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));
    mvc.perform(post(asset + "/release").session(session).header("X-CSRF-TOKEN", csrf).header("If-Match", "1"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    // 같은 변경 요청을 차단 전과 재차단 후에 보내 라이선스 변경에 차단이 필요한지 확인함.
    MockMultipartFile changedLicense = new MockMultipartFile("metadata", "", "application/json", """
        {"sourceKind":"CC_BY","sourceUrl":"https://example.org/image","creatorName":"Tom",
         "licenseName":"CC BY 2.5","licenseUrl":"https://creativecommons.org/licenses/by/2.5/",
         "usageNote":null,"rightsConfirmed":true}
        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    mvc.perform(multipart(asset + "/review").file(changedLicense)
        .file(new MockMultipartFile("evidence", "capture.png", "image/png", bytes)).session(session)
        .header("X-CSRF-TOKEN", csrf).header("If-Match", "\"1\""))
        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PHOTO_BLOCK_REQUIRED"));
    mvc.perform(post(asset + "/correct").session(session).header("X-CSRF-TOKEN", csrf).header("If-Match", "\"1\"")
        .contentType(MediaType.APPLICATION_JSON).content("{\"creatorName\":\"Tom\"}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.creatorName").value("Tom"))
        .andExpect(jsonPath("$.rightsCheckedAt").isNotEmpty());
    mvc.perform(post(asset + "/block").session(session)).andExpect(status().isForbidden());
    mvc.perform(post(asset + "/block").session(session).header("X-CSRF-TOKEN", csrf))
        .andExpect(status().isOk()).andExpect(jsonPath("$.rightsCheckedAt").isEmpty())
        .andExpect(jsonPath("$.blockedAt").isNotEmpty()).andExpect(jsonPath("$.rightsVersion").value("3"));
    mvc.perform(get(image)).andExpect(status().isNotFound());
    mvc.perform(get(image + "/large")).andExpect(status().isNotFound());
    mvc.perform(get(city.replace("/admin/", "/"))).andExpect(status().isOk()).andExpect(jsonPath("$.photos").isEmpty());
    mvc.perform(post(asset + "/release").session(session).header("X-CSRF-TOKEN", csrf).header("If-Match", "\"3\""))
        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PHOTO_REVIEW_REQUIRED"));
    mvc.perform(put(asset + "/evidence/hold").session(session).header("X-CSRF-TOKEN", csrf)
        .contentType(MediaType.APPLICATION_JSON).content("{\"retentionHold\":true}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].lastPublicEndAt").isNotEmpty());
    mvc.perform(multipart(asset + "/review").file(metadata).session(session)
        .header("X-CSRF-TOKEN", csrf).header("If-Match", "\"3\""))
        .andExpect(status().isOk()).andExpect(jsonPath("$.blockedAt").isNotEmpty())
        .andExpect(jsonPath("$.rightsCheckedAt").isNotEmpty()).andExpect(jsonPath("$.publiclyVisible").value(false));
    mvc.perform(get(image)).andExpect(status().isNotFound());
    mvc.perform(post(asset + "/block").session(session).header("X-CSRF-TOKEN", csrf))
        .andExpect(status().isOk()).andExpect(jsonPath("$.rightsCheckedAt").isEmpty());
    mvc.perform(post(asset + "/release").session(session).header("X-CSRF-TOKEN", csrf).header("If-Match", "\"4\""))
        .andExpect(status().isPreconditionFailed());
    mvc.perform(multipart(asset + "/review").file(changedLicense)
        .file(new MockMultipartFile("evidence", "capture.png", "image/png", bytes)).session(session)
        .header("X-CSRF-TOKEN", csrf).header("If-Match", "\"5\"")).andExpect(status().isOk())
        .andExpect(jsonPath("$.licenseName").value("CC BY 2.5")).andExpect(jsonPath("$.publiclyVisible").value(false));
    mvc.perform(post(asset + "/release").session(session).header("X-CSRF-TOKEN", csrf).header("If-Match", "\"6\""))
        .andExpect(status().isOk()).andExpect(jsonPath("$.publiclyVisible").value(true));
    mvc.perform(get(image)).andExpect(status().isOk());
    mvc.perform(get(image + "/large")).andExpect(status().isOk());
    MvcResult history = mvc.perform(get(asset + "/evidence").session(session)).andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(3)).andExpect(jsonPath("$.items[0].hasFile").value(true))
        .andExpect(jsonPath("$.items[0].checkedBy").value("1")).andExpect(jsonPath("$.items[0].retentionHold").value(true))
        .andExpect(jsonPath("$.items[2].lastPublicEndAt").isEmpty()).andReturn();
    String id = json.readTree(history.getResponse().getContentAsByteArray()).at("/items/0/id").asString();
    String proof = asset + "/evidence/" + id + "/file";
    mvc.perform(get(proof)).andExpect(status().isUnauthorized());
    mvc.perform(get(proof).session(session)).andExpect(status().isOk()).andExpect(content().bytes(bytes));
    return proof;
  }
}
