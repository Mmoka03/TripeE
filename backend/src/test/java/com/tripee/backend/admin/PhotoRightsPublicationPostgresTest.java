package com.tripee.backend.admin;

import com.tripee.backend.PostgresFailureGuard;
import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.AuditRepository;
import com.tripee.backend.repository.admin.PhotoRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository.Asset;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository.Evidence;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository;
import com.tripee.backend.service.admin.DraftService;
import com.tripee.backend.service.admin.EditLockService;
import com.tripee.backend.service.admin.PhotoFileService;
import com.tripee.backend.service.admin.PhotoService;
import com.tripee.backend.service.admin.SafetyService;
import com.tripee.backend.service.city.CityDetailService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static com.tripee.backend.admin.PublicationFixtures.png;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 사진 권리 변경과 도시 게시가 겹칠 때의 노출 범위와 검수 증빙을 실제 임시 파일과 PostgreSQL로 검증함.
 */
@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Execution(ExecutionMode.SAME_THREAD)
class PhotoRightsPublicationPostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityRepository cities;
  @Autowired AuditRepository audit;
  @Autowired PhotoRepository media;
  @Autowired PhotoRightsRepository rights;
  @Autowired SourceRepository sources;
  @Autowired DraftService drafts;
  @Autowired CityDetailService details;
  @Autowired SafetyService safety;
  @Autowired EditLockService locks;
  @Autowired TransactionTemplate transactions;
  @Autowired JdbcClient jdbc;
  @Autowired ObjectMapper json;
  @Autowired PhotoService photos;
  @Autowired PhotoFileService files;
  @TempDir static Path storage;

  /** 업로드와 조회 서비스가 같은 임시 디렉터리를 사용하도록 지정해 실패 전후의 파일을 직접 비교함. */
  @DynamicPropertySource
  static void photoDirectory(DynamicPropertyRegistry registry) {
    registry.add("tripee.photos.directory", storage::toString);
  }

  private final MockHttpSession editor = PublicationFixtures.editor();
  private final MockHttpSession reviewer = AdminTestSessions.authenticated("2", "B");
  private PostgresContention contention;
  private long city;
  private String lease;

  @BeforeEach
  void prepareCity() {
    contention = new PostgresContention(transactions, jdbc);
    city = cities.create(1, 1, null, null, null, null, null).cityId();
    lease = locks.acquire(city, 1, UUID.randomUUID(), editor).leaseToken();
  }

  @AfterEach
  void releaseLease() {
    locks.releaseSession(editor);
  }

  /**
   * 미리보기 후 유일한 사진을 차단하면 전체 게시는 거절되지만 안전정보는 독립 게시할 수 있어야 함.
   * 일반 초안은 그대로 남고 공개 상세에서는 차단된 사진이 빠져야 함.
   */
  @Test
  void blockAfterPreviewStopsGeneralPublicationButAllowsIndependentSafetyUpdate() throws IOException {
    long photo = upload(1);
    ObjectNode input = draft(photo);
    long published = publish(input);
    startNextDraft();
    JsonNode expectedVersion = preview(input.put("tagline", "게시 대기 중"));
    photos.block(city, photo, 2, reviewer);
    Versioned<JsonNode> savedDraft = drafts.find(city, 1, lease, editor);
    // 차단 시 실시간 권리 상태는 바뀌어도 미리보기에서 편집한 초안과 사진 연결은 남아야 함.
    assertThat(PublicationFixtures.expectedVersion(json, savedDraft.value())).isEqualTo(expectedVersion);
    assertThat(savedDraft.value().get("tagline").asString()).isEqualTo("게시 대기 중");
    assertThat(savedDraft.value().get("photos").values()).singleElement().satisfies(link -> {
      assertThat(link.at("/asset/id").asLong()).isEqualTo(photo);
      assertThat(link.get("asset").hasNonNull("blockedAt")).isTrue();
    });
    List<JsonNode> events = audit.list(city, null, 20);

    ApiException failure = assertThrows(ApiException.class,
        () -> drafts.publish(city, 1, lease, expectedVersion, editor));
    assertThat(failure.status().value()).isEqualTo(422);
    assertThat(failure.code()).isEqualTo("PUBLICATION_NOT_READY");
    assertThat(failure.violations()).anyMatch(v -> v.path().equals("/photos") && v.code().equals("REQUIRED"));
    assertThat(audit.list(city, null, 20)).isEqualTo(events);
    assertNotPublic(photo);

    ObjectNode notice = json.createObjectNode().put("reviewState", "UNVERIFIED");
    notice.putArray("items");
    Versioned<JsonNode> previous = safety.current(city);
    Versioned<JsonNode> update = safety.publish(city, 2, previous.version(), notice, reviewer);
    assertThat(update.version()).isNotEqualTo(previous.version());
    JsonNode detail = details.find(city).orElseThrow();
    assertThat(detail.get("revisionId").asLong()).isEqualTo(published);
    assertThat(detail.get("tagline").asString()).isEqualTo("일반 문안");
    assertThat(detail.get("photos").isEmpty()).isTrue();
    assertThat(detail.at("/safety/revisionId")).isEqualTo(update.value().get("revisionId"));
    assertThat(drafts.find(city, 1, lease, editor)).isEqualTo(savedDraft);
  }

  /**
   * 다른 사진으로 게시하고 차단된 사진을 재검수해도 명시적으로 해제하기 전까지는 노출되지 않아야 함.
   * 해제하면 최신 초점과 정정된 작가명이 표시되고, 과거 게시 이력에는 이전 값이 유지되어야 함.
   */
  @Test
  void republishingWithAnotherUsablePhotoPreservesBlockAndRestoresOnlyCurrentFocus() throws IOException {
    long first = upload(1);
    long second = upload(2);
    ObjectNode input = draft(first, second);
    long original = publish(input);
    startNextDraft();
    Asset blocked = photos.block(city, first, 2, reviewer);
    Asset corrected = photos.correct(city, first, 2, reviewer, etag(blocked),
        json.createObjectNode().put("creatorName", "정정한 작가"));
    // 재검수가 같은 작가명을 다시 저장하므로 정정 결과는 재검수 전에 확인함.
    assertThat(corrected.creatorName()).isEqualTo("정정한 작가");
    assertThat(corrected.blockedAt()).isEqualTo(blocked.blockedAt());
    assertThat(Long.parseLong(corrected.rightsVersion())).isEqualTo(Long.parseLong(blocked.rightsVersion()) + 1);
    assertThat(corrected.rightsCheckedAt()).isNull();
    ((ObjectNode) input.at("/photos/0")).put("focusX", 80);
    publish(input);
    assertOnlyVisible(second);
    assertNotPublic(first);

    Asset checked = photos.review(city, first, 2, reviewer, etag(corrected), self("정정한 작가"), null);
    assertOnlyVisible(second);
    assertNotPublic(first);
    photos.release(city, first, 2, reviewer, etag(checked));
    assertThat(files.read(first, false).bytes()).isNotEmpty();
    assertThat(files.read(first, false, true).bytes()).isNotEmpty();
    JsonNode visiblePhotos = details.find(city).orElseThrow().get("photos");
    assertThat(visiblePhotos.size()).isEqualTo(2);
    assertThat(visiblePhotos.at("/0/assetId").asLong()).isEqualTo(first);
    assertThat(visiblePhotos.at("/0/creatorName").asString()).isEqualTo("정정한 작가");
    assertThat(visiblePhotos.at("/0/focusX").asInt()).isEqualTo(80);
    assertThat(visiblePhotos.at("/1/assetId").asLong()).isEqualTo(second);
    JsonNode archived = audit.historicalPublication(city, original).orElseThrow();
    assertThat(archived.at("/snapshot/draft/photos/0/focusX").asInt()).isEqualTo(25);
    assertThat(archived.at("/snapshot/draft/photos/0/asset/creatorName").asString()).isEqualTo("A");
  }

  /**
   * 현재 게시본에서 빠진 사진은 차단 해제 후에도 두 크기 모두 비공개로 유지되어야 함.
   * 차단 시 기록된 증빙의 노출 종료 시각도 그대로 남아야 함.
   */
  @Test
  void releasingRemovedPhotoCannotExposeFilesFromAnOlderPublication() throws IOException {
    long old = upload(1);
    long kept = upload(2);
    ObjectNode input = draft(old, kept);
    publish(input);
    assertThat(files.read(old, false, true).bytes()).isNotEmpty();
    Asset blocked = photos.block(city, old, 2, reviewer);
    List<Evidence> ended = rights.evidence(city, old);
    assertThat(ended).singleElement().satisfies(proof -> assertThat(proof.lastPublicEndAt()).isNotNull());
    Asset reviewed = photos.review(city, old, 2, reviewer, etag(blocked), self("B"), null);
    List<Evidence> evidence = rights.evidence(city, old);
    assertThat(evidence).hasSize(2).containsAll(ended);
    startNextDraft();
    input.withArray("photos").remove(0);
    ((ObjectNode) input.at("/photos/0")).put("displayOrder", 1);
    publish(input);

    // 재게시와 차단 해제 중 어느 단계에서 기산일이 바뀌는지 구분하려고 해제 전후를 각각 비교함.
    assertThat(rights.evidence(city, old)).isEqualTo(evidence);
    Asset released = photos.release(city, old, 2, reviewer, etag(reviewed));
    assertThat(rights.evidence(city, old)).isEqualTo(evidence);
    assertThat(released.blockedAt()).isNull();
    assertThat(released.publiclyVisible()).isFalse();
    assertOnlyVisible(kept);
    assertNotPublic(old);
  }

  /**
   * 같은 권리 버전으로 두 검수가 경합하면 먼저 완료된 검수의 권리 정보와 증빙만 반영되어야 함.
   * 뒤늦게 거절된 요청은 첨부 파일이나 감사 이력을 남기지 않아야 함.
   */
  @Test
  void waitingReviewCannotOverwriteWinningRightsOrLeaveExtraEvidence() throws IOException {
    long photo = upload(1);
    Asset blocked = photos.block(city, photo, 2, reviewer);
    MockMultipartFile winningFile = png(2);
    MockMultipartFile staleFile = png(3);
    List<Path> existingFiles = evidenceFiles();
    ApiException rejected = contention.conflict(
        () -> photos.review(city, photo, 1, editor, etag(blocked), self("승인한 작가"), winningFile),
        () -> photos.review(city, photo, 2, reviewer, etag(blocked), self("이전 작가"), staleFile));
    assertThat(rejected.status()).isEqualTo(HttpStatus.PRECONDITION_FAILED);
    assertThat(rejected.code()).isEqualTo("RESOURCE_VERSION_MISMATCH");
    Asset currentAsset = rights.find(city, photo).orElseThrow();
    assertThat(currentAsset.creatorName()).isEqualTo("승인한 작가");
    assertThat(currentAsset.blockedAt()).isEqualTo(blocked.blockedAt());
    assertThat(Long.parseLong(currentAsset.rightsVersion())).isEqualTo(Long.parseLong(blocked.rightsVersion()) + 1);
    List<Evidence> evidence = rights.evidence(city, photo);
    assertThat(evidence).hasSize(2);
    Evidence proof = evidence.getFirst();
    assertThat(proof.checkedBy()).isEqualTo("1");
    assertThat(proof.rightsSnapshot().get("creatorName").asString()).isEqualTo(currentAsset.creatorName());
    assertThat(photos.evidenceFile(city, photo, Long.parseLong(proof.id()))).isEqualTo(winningFile.getBytes());
    assertThat(evidenceFiles()).containsAll(existingFiles).hasSize(existingFiles.size() + 1);
    assertThat(audit.list(city, null, 20)).filteredOn(e -> e.get("action").asString().equals("PHOTO_REVIEW"))
        .singleElement().satisfies(e -> assertThat(e.at("/actor/id").asString()).isEqualTo("1"));
  }

  /**
   * 감사 기록 실패 시 권리 변경을 롤백하고 새 첨부만 정리해 원본과 기존 증빙을 보존해야 함.
   * 같은 권리 버전으로 재시도하면 증빙과 감사 이력이 한 건씩 추가되어야 함.
   */
  @Test
  @EnabledIfSystemProperty(named = "tripee.testcontainers", matches = "true")
  void failedReviewAuditRollsBackRightsAndDiscardsOnlyNewEvidence() throws IOException {
    MockMultipartFile original = png(1);
    long photo = Long.parseLong(photos.upload(city, 1, lease, editor, original, self("A"), png(2)).id());
    Asset blocked = photos.block(city, photo, 2, reviewer);
    List<Evidence> before = rights.evidence(city, photo);
    List<Path> existingFiles = evidenceFiles();
    List<JsonNode> events = audit.list(city, null, 20);
    MockMultipartFile attachment = png(3);
    PostgresFailureGuard.rejectAudit(city, "PHOTO_REVIEW",
        () -> photos.review(city, photo, 2, reviewer, etag(blocked), self("B"), attachment));

    assertThat(rights.find(city, photo).orElseThrow()).isEqualTo(blocked);
    assertThat(rights.evidence(city, photo)).isEqualTo(before);
    assertThat(audit.list(city, null, 20)).isEqualTo(events);
    assertThat(evidenceFiles()).isEqualTo(existingFiles);
    assertThat(photos.original(city, photo)).isEqualTo(original.getBytes());
    assertThat(photos.evidenceFile(city, photo, Long.parseLong(before.getFirst().id()))).isEqualTo(png(2).getBytes());
    Asset retried = photos.review(city, photo, 2, reviewer, etag(blocked), self("B"), attachment);
    assertThat(rights.find(city, photo)).contains(retried);
    List<Evidence> proofs = rights.evidence(city, photo);
    assertThat(proofs).hasSize(before.size() + 1).containsAll(before);
    assertThat(proofs.getFirst().checkedBy()).isEqualTo("2");
    assertThat(photos.evidenceFile(city, photo, Long.parseLong(proofs.getFirst().id()))).isEqualTo(attachment.getBytes());
    assertThat(evidenceFiles()).containsAll(existingFiles).hasSize(existingFiles.size() + 1);
    assertRightsAudit(events, "PHOTO_REVIEW", "2", blocked, retried);
  }

  /**
   * 공개 사진의 차단 또는 해제 이력을 기록할 수 없으면 파일 접근 권한과 증빙의 노출 종료 시각도 롤백되어야 함.
   * 같은 요청을 다시 실행하면 권리 버전과 감사 이력은 한 번만 증가해야 함.
   */
  @ParameterizedTest
  @ValueSource(strings = {"PHOTO_BLOCK", "PHOTO_RELEASE"})
  @EnabledIfSystemProperty(named = "tripee.testcontainers", matches = "true")
  void failedExposureAuditRestoresPhotoAndEvidenceUntilRetry(String action) throws IOException {
    long photo = upload(1);
    publish(draft(photo));
    boolean release = action.equals("PHOTO_RELEASE");
    if (release) {
      Asset blocked = photos.block(city, photo, 2, reviewer);
      photos.review(city, photo, 2, reviewer, etag(blocked), self("B"), null);
    }
    Asset before = rights.find(city, photo).orElseThrow();
    List<Evidence> evidence = rights.evidence(city, photo);
    List<JsonNode> history = audit.list(city, null, 20);
    assertThat(before.publiclyVisible()).isEqualTo(!release);
    assertThat(evidence).hasSize(release ? 2 : 1);
    // 차단 전부터 존재하던 최초 증빙에만 노출 종료 시각이 기록되어 있음.
    assertThat(evidence.getLast().lastPublicEndAt() != null).isEqualTo(release);

    Supplier<Asset> change = release
        ? () -> photos.release(city, photo, 2, reviewer, etag(before))
        : () -> photos.block(city, photo, 2, reviewer);
    PostgresFailureGuard.rejectAudit(city, action, change::get);
    assertThat(rights.find(city, photo)).contains(before);
    assertThat(rights.evidence(city, photo)).isEqualTo(evidence);
    assertThat(audit.list(city, null, 20)).isEqualTo(history);
    assertPhotoExposure(photo, !release);

    Asset retried = change.get();
    assertThat(retried.publiclyVisible()).isEqualTo(release);
    assertThat(Long.parseLong(retried.rightsVersion())).isEqualTo(Long.parseLong(before.rightsVersion()) + 1);
    assertPhotoExposure(photo, release);
    List<Evidence> after = rights.evidence(city, photo);
    assertThat(after).usingRecursiveComparison().ignoringFields("lastPublicEndAt").isEqualTo(evidence);
    assertThat(after).allSatisfy(item -> assertThat(item.lastPublicEndAt() == null).isEqualTo(release));
    assertRightsAudit(history, action, "2", before, retried);
  }

  /** 먼저 완료된 재검수로 권리 버전이 바뀌면 대기 중인 이전 버전의 해제 요청이 사진을 다시 공개할 수 없어야 함. */
  @Test
  void waitingReleaseCannotExposePhotoAfterAnotherReview() throws IOException {
    long photo = upload(1);
    publish(draft(photo));
    Asset blocked = photos.block(city, photo, 2, reviewer);
    Asset checked = photos.review(city, photo, 2, reviewer, etag(blocked), self("이전 작가"), null);
    List<Evidence> before = rights.evidence(city, photo);
    List<JsonNode> history = audit.list(city, null, 20);

    ApiException stale = contention.conflict(
        () -> photos.review(city, photo, 1, editor, etag(checked), self("최신 작가"), null),
        () -> photos.release(city, photo, 2, reviewer, etag(checked)));
    assertThat(stale.status()).isEqualTo(HttpStatus.PRECONDITION_FAILED);
    assertThat(stale.code()).isEqualTo("RESOURCE_VERSION_MISMATCH");
    Asset latest = rights.find(city, photo).orElseThrow();
    assertThat(latest.creatorName()).isEqualTo("최신 작가");
    assertThat(latest.blockedAt()).isEqualTo(blocked.blockedAt());
    assertThat(rights.evidence(city, photo)).hasSize(before.size() + 1).containsAll(before);
    assertPhotoExposure(photo, false);
    assertRightsAudit(history, "PHOTO_REVIEW", "1", checked, latest);

    photos.release(city, photo, 2, reviewer, etag(latest));
    assertPhotoExposure(photo, true);
  }

  /**
   * 원본이 없는 기존 사진을 직접 촬영으로 재검수하면 거절되어야 함.
   * CC0 근거로 재검수하고 차단을 해제하면 두 크기 모두 기존 파일을 제공해야 함.
   */
  @Test
  void legacyPhotoWithoutOriginalRejectsSelfReviewAndCanRecoverWithVerifiedLicense() throws IOException {
    String key = "legacy-" + city + ".png";
    byte[] bytes = png(1).getBytes();
    Files.write(storage.resolve(key), bytes);
    long photo = Long.parseLong(media.insert(city, key, "https://example.org/a", "A", "CC0 1.0",
        "https://creativecommons.org/publicdomain/zero/1.0/", null, true).id());
    publish(draft(photo));
    Asset blocked = photos.block(city, photo, 2, reviewer);
    assertThat(blocked.hasOriginal()).isFalse();
    MockMultipartFile attachment = png(2);
    List<Path> existingFiles = evidenceFiles();
    ApiException failure = assertThrows(ApiException.class,
        () -> photos.review(city, photo, 2, reviewer, etag(blocked), self("B"), attachment));
    assertThat(failure.status().value()).isEqualTo(422);
    assertThat(failure.code()).isEqualTo("VALIDATION_FAILED");
    assertThat(evidenceFiles()).isEqualTo(existingFiles);
    assertThat(rights.find(city, photo).orElseThrow()).isEqualTo(blocked);

    JsonNode cc0 = json.readTree("""
        {"sourceKind":"CC0","sourceUrl":"https://example.org/a","creatorName":"A","licenseName":"CC0 1.0",
         "licenseUrl":"https://creativecommons.org/publicdomain/zero/1.0/","usageNote":null,"rightsConfirmed":true}
        """);
    Asset checked = photos.review(city, photo, 2, reviewer, etag(blocked), cc0, attachment);
    photos.release(city, photo, 2, reviewer, etag(checked));
    assertOnlyVisible(photo);
    assertThat(files.read(photo, false).bytes()).isEqualTo(bytes);
    assertThat(files.read(photo, false, true).bytes()).isEqualTo(bytes);
  }

  private ObjectNode draft(long... ids) {
    String source = sources.create("https://example.org/rights-" + city,
        "출처", "공공기관", "GOVERNMENT", "WEBSITE", null).id();
    return PublicationFixtures.draft(json, source, ids);
  }

  /** 게시로 해제된 편집권을 다시 얻고 현재 게시본에서 다음 초안을 생성함. */
  private void startNextDraft() {
    lease = locks.acquire(city, 1, UUID.randomUUID(), editor).leaseToken();
    drafts.create(city, 1, lease, editor);
  }

  /** 초안을 저장한 뒤 게시 조건 통과를 확인하고 실제 게시 요청에 재사용할 버전 정보를 반환함. */
  private JsonNode preview(JsonNode input) {
    Versioned<JsonNode> currentDraft = drafts.find(city, 1, lease, editor);
    JsonNode savedDraftData = drafts.replace(city, 1, lease, currentDraft.version(), input, editor).value();
    ObjectNode expected = PublicationFixtures.expectedVersion(json, savedDraftData);
    DraftService.Preview preview = drafts.preview(city, 1, lease, expected, editor);
    assertThat(preview.violations()).isEmpty();
    assertThat(preview.canPublish()).isTrue();
    return expected;
  }

  private long publish(JsonNode input) {
    return drafts.publish(city, 1, lease, preview(input), editor).revisionId();
  }

  /** 감사 상세에서 변경 전후의 권리 상태를 구분하고 비공개 메모와 파일 경로가 복제되지 않는지 확인함. */
  private void assertRightsAudit(List<JsonNode> history, String action, String actorId, Asset before, Asset after) {
    List<JsonNode> events = audit.list(city, null, 20);
    assertThat(events).hasSize(history.size() + 1);
    assertThat(events.subList(1, events.size())).isEqualTo(history);
    JsonNode summary = events.getFirst();
    assertThat(summary.get("action").asString()).isEqualTo(action);
    assertThat(summary.at("/actor/id").asString()).isEqualTo(actorId);
    JsonNode event = audit.find(summary.get("id").asLong()).orElseThrow();
    assertRightsSnapshot(event.get("beforeData"), before);
    assertRightsSnapshot(event.get("afterData"), after);
  }

  /** 감사 기록은 해당 시점의 권리 상태를 보존하되 원본과 증빙에 접근할 수 있는 정보를 제외해야 함. */
  private void assertRightsSnapshot(JsonNode snapshot, Asset asset) {
    assertThat(snapshot.get("photoId").asString()).isEqualTo(asset.id());
    assertThat(snapshot.get("creatorName").asString()).isEqualTo(asset.creatorName());
    assertThat(snapshot.get("rightsVersion").asString()).isEqualTo(asset.rightsVersion());
    assertThat(snapshot.get("publiclyVisible").asBoolean()).isEqualTo(asset.publiclyVisible());
    assertThat(snapshot.get("rightsCheckedAt").isNull()).isEqualTo(asset.rightsCheckedAt() == null);
    assertThat(snapshot.get("blockedAt").isNull()).isEqualTo(asset.blockedAt() == null);
    assertThat(snapshot.propertyNames()).doesNotContain("usageNote", "originalKey", "evidenceKey", "originalSha256");
    assertThat(snapshot.toString()).doesNotContain("originals/", "evidence/");
    if (asset.usageNote() != null) assertThat(snapshot.toString()).doesNotContain(asset.usageNote());
  }

  /** 상세 응답과 두 크기의 파일 접근 결과가 한 장뿐인 사진의 공개 상태와 일치하는지 검사함. */
  private void assertPhotoExposure(long photo, boolean visible) {
    if (visible) {
      assertOnlyVisible(photo);
      for (boolean large : List.of(false, true)) {
        assertThat(files.read(photo, false, large).bytes()).isNotEmpty();
      }
    } else {
      assertThat(details.find(city).orElseThrow().get("photos").isEmpty()).isTrue();
      assertNotPublic(photo);
    }
  }

  private void assertOnlyVisible(long photo) {
    JsonNode visible = details.find(city).orElseThrow().get("photos");
    assertThat(visible.size()).isEqualTo(1);
    assertThat(visible.at("/0/assetId").asLong()).isEqualTo(photo);
  }

  /** 관리자가 두 크기의 파일을 읽을 수 있는지도 확인해 실제 파일 누락과 일반 사용자 접근 차단을 구분함. */
  private void assertNotPublic(long photo) {
    for (boolean large : List.of(false, true)) {
      ApiException failure = assertThrows(ApiException.class, () -> files.read(photo, false, large));
      assertThat(failure.status()).isEqualTo(HttpStatus.NOT_FOUND);
      assertThat(files.read(photo, true, large).bytes()).isNotEmpty();
    }
  }

  /** DB에 연결되지 않은 첨부 파일도 발견할 수 있도록 증빙 디렉터리의 파일 경로를 정렬해 반환함. */
  private List<Path> evidenceFiles() throws IOException {
    Path evidence = storage.resolve("evidence");
    if (Files.notExists(evidence)) return List.of();
    try (Stream<Path> paths = Files.list(evidence)) {
      return paths.sorted().toList();
    }
  }

  private long upload(int color) throws IOException {
    return Long.parseLong(photos.upload(city, 1, lease, editor, png(color), self("A"), null).id());
  }

  private JsonNode self(String creator) {
    return PublicationFixtures.self(json, creator);
  }

  private static String etag(Asset asset) {
    return '"' + asset.rightsVersion() + '"';
  }
}
