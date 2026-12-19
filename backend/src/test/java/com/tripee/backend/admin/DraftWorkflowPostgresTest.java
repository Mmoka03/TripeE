package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.service.admin.PhotoCleanupService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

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

  private static Path createPhotoRoot() {
    try {
      return Files.createTempDirectory("tripee-photo-test-");
    } catch (IOException failure) {
      throw new IllegalStateException(failure);
    }
  }

  @DynamicPropertySource
  static void storage(DynamicPropertyRegistry registry) {
    registry.add("tripee.photos.directory", PHOTO_ROOT::toString);
  }

  @AfterAll
  static void removeEmptyPhotoRoot() throws Exception {
    try (var files = Files.list(PHOTO_ROOT)) {
      for (var file : files.toList()) Files.deleteIfExists(file);
    }
    Files.deleteIfExists(PHOTO_ROOT);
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

  private record DraftVersion(String revisionId, String etag) {
    String initialExpectation() {
      return "{\"expectedRevisionId\":\"" + revisionId
          + "\",\"expectedEditVersion\":\"0\"}";
    }
  }

  private record Photo(String id, String imageUrl) {}

  @Test
  void publicEndpointsAllowAnonymousReadsButAdminSessionRequiresLogin() throws Exception {
    mvc.perform(get("/api/v1/cities")).andExpect(status().isOk());
    mvc.perform(get("/api/v1/tags")).andExpect(status().isOk());
    mvc.perform(get("/api/v1/search").param("q", "교토")).andExpect(status().isOk());
    mvc.perform(get("/api/v1/cities").param("countryCode", "invalid")).andExpect(status().isBadRequest());
    mvc.perform(get("/api/v1/admin/session")).andExpect(status().isUnauthorized());
  }

  @Test
  void rejectsPlainTextCityCreationWithProblemDetails() throws Exception {
    signIn();
    mvc.perform(post("/api/v1/admin/cities").session(session).header("X-CSRF-TOKEN", csrf)
        .contentType(MediaType.TEXT_PLAIN).content("{}"))
        .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.type").value("about:blank"))
        .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE")).andExpect(jsonPath("$.traceId").isNotEmpty());
  }

  @Test
  void rejectsLeaseTokenFromAnotherSession() throws Exception {
    startEditing();
    var sessionB = AdminTestSessions.authenticated("2", "B");
    mvc.perform(get(path + "/draft").session(sessionB).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EDIT_LOCK_NOT_OWNED"));
  }

  @Test
  void rejectsUploadWithoutMetadata() throws Exception {
    startEditing();
    mvc.perform(multipart(path + "/photo-assets").file(pngFile()).session(session)
        .header("X-CSRF-TOKEN", csrf).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.type").value("about:blank"))
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST")).andExpect(jsonPath("$.traceId").isNotEmpty());
  }

  @Test
  void rejectsInvalidImageBytes() throws Exception {
    startEditing();
    var invalidFile = new MockMultipartFile("file", "bad.png", "image/png", new byte[]{0, 1, 2, 3});
    mvc.perform(multipart(path + "/photo-assets").file(invalidFile).file(photoMetadata())
        .session(session).header("X-CSRF-TOKEN", csrf).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isUnsupportedMediaType());
  }

  @Test
  void rejectsSchemeRelativePhotoUrlWithMetadataPath() throws Exception {
    startEditing();
    var metadata = photoMetadata("//example.org/image", "CC0");
    mvc.perform(multipart(path + "/photo-assets").file(pngFile()).file(metadata)
        .session(session).header("X-CSRF-TOKEN", csrf).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.violations[0].path").value("/metadata/sourceUrl"));
  }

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

  @Test
  void rejectsMissingRightsEvidence() throws Exception {
    startEditing();
    var uncheckedRights = photoMetadata("https://example.org/image", null);
    mvc.perform(multipart(path + "/photo-assets").file(pngFile()).file(uncheckedRights)
        .session(session).header("X-CSRF-TOKEN", csrf).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.violations[0].path").value("/metadata/usageNote"));
  }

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

  @Test
  void rejectsStalePublicationDiscardAndSaveWithoutOverwritingDraft() throws Exception {
    startEditing();
    var initial = initialDraft();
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

  @Test
  void requiresIfMatchOnDraftSave() throws Exception {
    startEditing();
    mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(BASIC_DRAFT))
        .andExpect(status().isPreconditionRequired());
  }

  @Test
  void rollsBackUnknownTagWithoutOverwritingDraft() throws Exception {
    startEditing();
    var initial = initialDraft();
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

  @Test
  void reportsUnknownSafetySourceRelativeToEachRequestAndPreservesDraft() throws Exception {
    startEditing();
    var initial = initialDraft();
    String currentEtag = saveFirstDraft(initial);
    String safetyEtag = initialSafetyEtag();
    String invalidSafety = """
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","assessment":"CAUTION",
         "officialLevel":null,"scopeType":"CITY","originalScopeText":"도시","cityCoverage":"WHOLE_CITY",
         "cityScopeNote":"전역","title":"제목","body":"본문","displayOrder":1,
         "effectiveFrom":null,"effectiveUntil":null,"sources":[{"sourceDocumentId":"9223372036854775807",
         "evidenceNote":"검수","reviewAction":"CONFIRM"}]}]}
        """;
    var invalidSafetyDraft = (ObjectNode) json.readTree(BASIC_DRAFT);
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
    var invalidSafetyReview = json.createObjectNode().put("expectedRevisionId", initial.revisionId())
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

  @Test
  void safetyConflictPreservesCurrentDraftAndReportsBothVersions() throws Exception {
    startEditing();
    var initial = initialDraft();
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

  @Test
  void suggestionErrorsLeaveDraftUnchanged() throws Exception {
    startEditing();
    var initial = initialDraft();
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

    var content = draftWithContent(sourceId);
    content.withArray("photos").addObject().put("photoAssetId", photo.id()).put("displayOrder", 1)
        .put("altText", "교토").putNull("caption");
    String revisionId = saveContentAndKeepReviews(currentEtag, content).revisionId();
    reviewAndPublish(revisionId, safetyRevision);
    verifyPublication(revisionId, photo.imageUrl());

    acquireLease();
    hideAndSetPreparing();
    discardNewDraft();
    deleteCityAndVerifyCleanup();
  }

  @Test
  void invalidSourceAfterKeepingReviewsPreservesDraft() throws Exception {
    startEditing();
    String currentEtag = saveFirstDraft(initialDraft());
    var saved = saveContentAndKeepReviews(currentEtag, draftWithContent(createSource()));
    var resubmit = saved.input();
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

  private void signIn() throws Exception {
    session = AdminTestSessions.authenticated("1", "A");
    csrf = AdminTestSessions.csrfFor(mvc, json, session);
  }

  private void startEditing() throws Exception {
    signIn();
    var created = mvc.perform(post("/api/v1/admin/cities").session(session).header("X-CSRF-TOKEN", csrf)
        .contentType(MediaType.APPLICATION_JSON).content("""
          {"countryId":"1","nameKo":null,"nameEn":null,"coordinates":null,"tagline":null}
          """)).andExpect(status().isCreated()).andReturn();
    cityId = json.readTree(created.getResponse().getContentAsByteArray()).at("/city/id").asString();
    path = "/api/v1/admin/cities/" + cityId;
    acquireLease();
  }

  private void acquireLease() throws Exception {
    var acquired = mvc.perform(post(path + "/edit-lock").session(session).header("X-CSRF-TOKEN", csrf)
        .contentType(MediaType.APPLICATION_JSON).content("""
          {"editorInstanceId":"8c460af2-46de-46fa-aae5-53c47710c2ce"}
          """)).andExpect(status().isCreated()).andReturn();
    lease = json.readTree(acquired.getResponse().getContentAsByteArray()).get("leaseToken").asString();
    assertThat(RepositoryFixtures.hasBinding(session, Long.parseLong(cityId))).isTrue();
  }

  private static MockMultipartFile pngFile() throws Exception {
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", bytes);
    return new MockMultipartFile("file", "test.png", "image/png", bytes.toByteArray());
  }

  private MockMultipartFile photoMetadata() {
    return photoMetadata("https://example.org/image", "CC0");
  }

  private MockMultipartFile photoMetadata(String url, String licenseName) {
    var metadata = json.createObjectNode().put("sourceUrl", url).putNull("creatorName")
        .put("licenseName", licenseName).putNull("licenseUrl").putNull("usageNote").put("rightsConfirmed", true);
    return new MockMultipartFile("metadata", "", "application/json", json.writeValueAsBytes(metadata));
  }

  private Photo uploadPhoto() throws Exception {
    var uploaded = mvc.perform(multipart(path + "/photo-assets").file(pngFile()).file(photoMetadata())
        .session(session).header("X-CSRF-TOKEN", csrf).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isCreated()).andReturn();
    var asset = json.readTree(uploaded.getResponse().getContentAsByteArray());
    String imageUrl = asset.get("imageUrl").asString();
    String photoId = asset.get("id").asString();
    mvc.perform(get(path + "/photo-assets").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(photoId))
        .andExpect(jsonPath("$.items[0].rightsCheckedAt").isNotEmpty());
    mvc.perform(get(imageUrl)).andExpect(status().isNotFound());
    mvc.perform(get(imageUrl).session(session)).andExpect(status().isOk()).andExpect(content().contentType(MediaType.IMAGE_PNG));
    return new Photo(photoId, imageUrl);
  }

  private DraftVersion initialDraft() throws Exception {
    var original = mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andReturn();
    String etag = original.getResponse().getHeader("ETag");
    var initialDraft = json.readTree(original.getResponse().getContentAsByteArray());
    return new DraftVersion(initialDraft.get("revisionId").asString(), etag);
  }

  private String saveFirstDraft(DraftVersion initial) throws Exception {
    var saved = mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", initial.etag())
        .contentType(MediaType.APPLICATION_JSON).content(BASIC_DRAFT))
        .andExpect(status().isOk()).andExpect(jsonPath("$.nameKo").value("교토"))
        .andExpect(jsonPath("$.editVersion").value("1")).andReturn();
    assertThat(saved.getResponse().getHeader("ETag")).isNotEqualTo(initial.etag());
    return saved.getResponse().getHeader("ETag");
  }

  private String initialSafetyEtag() throws Exception {
    var safety = mvc.perform(get(path + "/safety").session(session)).andExpect(status().isOk())
        .andExpect(jsonPath("$.revisionId").isEmpty()).andReturn();
    return safety.getResponse().getHeader("ETag");
  }

  private String publishSafety(String safetyEtag) throws Exception {
    var publishedSafety = mvc.perform(put(path + "/safety").session(session).header("X-CSRF-TOKEN", csrf)
        .header("If-Match", safetyEtag).contentType(MediaType.APPLICATION_JSON)
        .content("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.revisionId").isNotEmpty()).andReturn();
    return json.readTree(publishedSafety.getResponse().getContentAsByteArray()).get("revisionId").asString();
  }

  private String createSource() throws Exception {
    var sourceResponse = mvc.perform(post("/api/v1/admin/source-documents").session(session)
        .header("X-CSRF-TOKEN", csrf).contentType(MediaType.APPLICATION_JSON)
        .content("{\"url\":\"https://example.org/source\",\"title\":\"자료\",\"publisher\":null}"))
        .andExpect(status().isCreated()).andReturn();
    return json.readTree(sourceResponse.getResponse().getContentAsByteArray()).get("id").asString();
  }

  private record ReviewedDraft(String revisionId, String etag, ObjectNode input) {}

  private ObjectNode draftWithContent(String sourceId) {
    String itemTemplate = """
        {"id":null,"kind":"%s","title":"제목","body":"본문","displayOrder":1,"isSelected":true,
         "sources":[{"sourceDocumentId":"%s","evidenceNote":"확인","reviewAction":"CONFIRM"}]}
        """;
    var content = (ObjectNode) json.readTree(BASIC_DRAFT);
    var items = content.withArray("contentItems");
    for (String kind : List.of("EXPERIENCE", "VISIT_PERIOD", "ARRIVAL", "LOCAL_TRANSPORT")) {
      items.add(json.readTree(itemTemplate.formatted(kind, sourceId)));
    }
    return content;
  }

  private ReviewedDraft saveContentAndKeepReviews(String currentEtag, ObjectNode content) throws Exception {
    var readyResponse = mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", currentEtag)
        .contentType(MediaType.APPLICATION_JSON).content(content.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.editVersion").value("2")).andReturn();
    var draft = json.readTree(readyResponse.getResponse().getContentAsByteArray());
    var resubmit = content.deepCopy();
    for (var inputItem : resubmit.get("contentItems")) {
      for (var savedItem : draft.get("contentItems")) {
        if (inputItem.get("kind").asString().equals(savedItem.get("kind").asString())) {
          ((ObjectNode) inputItem).set("id", savedItem.get("id"));
          ((ObjectNode) inputItem.get("sources").get(0)).put("reviewAction", "KEEP");
        }
      }
    }
    var updated = mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", readyResponse.getResponse().getHeader("ETag"))
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(resubmit)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.editVersion").value("3"))
        .andExpect(jsonPath("$.contentItems[0].sources[0].checkedAt").isNotEmpty()).andReturn();
    String updatedEtag = updated.getResponse().getHeader("ETag");
    return new ReviewedDraft(draft.get("revisionId").asString(), updatedEtag, resubmit);
  }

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

  private void verifyPublication(String revisionId, String imageUrl) throws Exception {
    assertThat(RepositoryFixtures.hasBinding(session, Long.parseLong(cityId))).isFalse();
    mvc.perform(get(path + "/revisions/" + revisionId).session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.cityId").value(cityId))
        .andExpect(jsonPath("$.snapshot.safety.publishedAt").isNotEmpty())
        .andExpect(jsonPath("$.snapshot.safety.publishedBy.id").value("1"))
        .andExpect(jsonPath("$.snapshot.country.nameKo").value("일본"));
    var events = mvc.perform(get("/api/v1/admin/audit-events").param("cityRefId", cityId).session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].action").value("PUBLISH")).andReturn();
    String eventId = json.readTree(events.getResponse().getContentAsByteArray()).at("/items/0/id").asString();
    mvc.perform(get("/api/v1/admin/audit-events/" + eventId).session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.action").value("PUBLISH"))
        .andExpect(jsonPath("$.snapshotSchemaVersion").value(2))
        .andExpect(jsonPath("$.afterData.schemaVersion").value(2));
    mvc.perform(get("/api/v1/cities/" + cityId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.photos[0].imageUrl").value(imageUrl))
        .andExpect(jsonPath("$.experiences[0].sources[0].sourceDocumentId").isNotEmpty())
        .andExpect(jsonPath("$..storageKey").doesNotExist())
        .andExpect(jsonPath("$..evidenceNote").doesNotExist())
        .andExpect(jsonPath("$..checkedBy").doesNotExist());
    mvc.perform(get(imageUrl)).andExpect(status().isOk()).andExpect(content().contentType(MediaType.IMAGE_PNG));
  }

  private void hideAndSetPreparing() throws Exception {
    var publicCity = mvc.perform(get(path).session(session)).andExpect(status().isOk()).andReturn();
    var hidden = mvc.perform(patch(path).session(session).header("X-CSRF-TOKEN", csrf)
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

  private void discardNewDraft() throws Exception {
    var createdDraft = mvc.perform(post(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease)).andExpect(status().isCreated()).andReturn();
    mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andExpect(jsonPath("$.nameKo").value("교토"));
    var partial = mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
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

  private void deleteCityAndVerifyCleanup() throws Exception {
    var city = mvc.perform(get(path).session(session)).andExpect(status().isOk()).andReturn();
    mvc.perform(delete(path).session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", city.getResponse().getHeader("ETag")))
        .andExpect(status().isNoContent());
    mvc.perform(get(path).session(session)).andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/admin/audit-events").param("cityRefId", cityId).session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].action").value("DELETE"));
    cleanup.cleanup();
    try (var files = Files.list(PHOTO_ROOT)) {
      assertThat(files).isEmpty();
    }
  }
}
