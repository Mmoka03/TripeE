package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository.Asset;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository.Evidence;
import jakarta.servlet.http.HttpSession;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 도시 사진 등록과 별도의 권리 검수 절차를 관리하며 변경 이력과 비공개 증빙을 구분함. */
@Service
@Profile("postgres")
public class PhotoService {
  private final PhotoRightsRepository photos;
  private final EditLockService locks;
  private final PhotoImageStore images;
  private final PhotoPrivateFiles files;
  private final TransactionTemplate transactions;
  private final ObjectMapper json;
  private final Clock clock;

  public PhotoService(PhotoRightsRepository photos, EditLockService locks, TransactionTemplate transactions,
                      ObjectMapper json, Clock clock,
                      @Value("${tripee.photos.directory:./data/photos}") String storage) {
    this.photos = photos;
    this.locks = locks;
    this.transactions = transactions;
    this.json = json;
    this.clock = clock;
    Path root = Path.of(storage).toAbsolutePath().normalize();
    this.images = new PhotoImageStore(root);
    this.files = new PhotoPrivateFiles(root);
  }

  public record Items<T>(List<T> items) {}

  /** 편집권을 검증한 세션에 도시의 사진 목록을 제공함. */
  public Items<Asset> list(long city, long actor, String token, HttpSession session) {
    return locks.withLease(city, actor, token, session, () -> rights(city));
  }

  /** 편집권을 획득하지 않아도 검수할 수 있도록 사진별 권리 상태를 조회함. */
  public Items<Asset> rights(long city) {
    return new Items<>(photos.list(city));
  }

  /** 파일 처리 전후로 편집권을 검증하고 등록에 실패하면 원본, 가공 이미지와 증빙을 정리함. */
  public Asset upload(long city, long actor, String token, HttpSession session, MultipartFile file,
                      JsonNode metadata, MultipartFile evidence) {
    PhotoRights rights = PhotoRights.verified(metadata);
    locks.withLease(city, actor, token, session, () -> null);
    PhotoImageStore.Stored stored = images.save(file);
    String key = null;
    try {
      key = files.saveEvidence(evidence);
      String attachment = key;
      return locks.withLease(city, actor, token, session, () -> {
        JsonNode snapshot = snapshot(rights, true);
        long id = photos.register(city, stored.panelKey(), stored.largeKey(), stored.originalKey(),
            stored.sha256(), snapshot);
        photos.recordEvidence(city, id, actor, snapshot, attachment);
        return find(city, id);
      });
    } catch (RuntimeException failure) {
      files.discard(key, failure);
      images.discard(stored, failure);
      throw failure;
    }
  }

  /** 사진 처리 방식과 검수한 권리 정보를 한 시점의 기록으로 묶음. */
  private JsonNode snapshot(PhotoRights rights, boolean converted) {
    tools.jackson.databind.node.ObjectNode snapshot = json.valueToTree(rights);
    return snapshot.put("processingNote",
        converted ? "원본 방향 보정·웹용 축소 및 JPEG 압축·메타데이터 제거, 화면 크롭" : "기존 서비스용 파일, 화면 크롭");
  }

  /** 권리 버전을 미리 조회하지 않은 경우에도 긴급 차단을 허용함. */
  public Asset block(long city, long photo, long actor, HttpSession session) {
    return change(city, photo, actor, session, null, "PHOTO_BLOCK", before -> photos.block(city, photo));
  }

  /** 다른 권리 정보에 영향을 주지 않도록 저작자 이름만 정정함. */
  public Asset correct(long city, long photo, long actor, HttpSession session, String version, JsonNode body) {
    String creator = PhotoRights.correction(body);
    return change(city, photo, actor, session, version, "PHOTO_CORRECT",
        before -> photos.correct(city, photo, creator));
  }

  /** 직접 촬영 원본과 라이선스 변경 시 차단 여부를 확인한 뒤 검수 결과와 증빙을 함께 기록함. */
  public Asset review(long city, long photo, long actor, HttpSession session, String version,
                      JsonNode metadata, MultipartFile evidence) {
    PhotoRights rights = PhotoRights.verified(metadata);
    String key = files.saveEvidence(evidence);
    try {
      return change(city, photo, actor, session, version, "PHOTO_REVIEW", before -> {
        if ("SELF".equals(rights.sourceKind()) && !before.hasOriginal()) throw PhotoRights.invalid();
        if (before.blockedAt() == null && (!Objects.equals(before.licenseName(), rights.licenseName())
            || !Objects.equals(before.licenseUrl(), rights.licenseUrl())
            || before.sourceKind() != null && !before.sourceKind().equals(rights.sourceKind()))) {
          throw new ApiException(HttpStatus.CONFLICT, "PHOTO_BLOCK_REQUIRED", "라이선스를 바꾸기 전에 사진을 차단해 주세요.");
        }
        JsonNode snapshot = snapshot(rights, before.hasOriginal());
        photos.review(city, photo, snapshot);
        photos.recordEvidence(city, photo, actor, snapshot, key);
      });
    } catch (RuntimeException failure) {
      files.discard(key, failure);
      throw failure;
    }
  }

  /** 차단된 사진에 검수 시각과 출처 유형이 모두 있어야 공개 차단을 해제함. */
  public Asset release(long city, long photo, long actor, HttpSession session, String version) {
    return change(city, photo, actor, session, version, "PHOTO_RELEASE", before -> {
      if (before.blockedAt() == null || before.rightsCheckedAt() == null || before.sourceKind() == null) {
        throw new ApiException(HttpStatus.CONFLICT, "PHOTO_REVIEW_REQUIRED", "차단한 사진의 권리를 먼저 재검수해 주세요.");
      }
      photos.release(city, photo);
    });
  }

  private Asset find(long city, long photo) {
    return photos.find(city, photo).orElseThrow(PhotoService::notFound);
  }

  /** 사진 잠금을 얻은 뒤 세션과 작업별 버전 조건을 검사하고 권리 변경과 감사 이력을 함께 커밋함. */
  private Asset change(long city, long photo, long actor, HttpSession session,
                       String version, String action, Consumer<Asset> operation) {
    return transactions.execute(status -> {
      photos.lock(city, photo);
      AdminSession.requireActive(session, clock.instant());
      Asset before = find(city, photo);
      if (!"PHOTO_BLOCK".equals(action)) {
        if (version == null) {
          throw new ApiException(HttpStatus.PRECONDITION_REQUIRED, "PRECONDITION_REQUIRED", "사진 권리 버전이 필요해요.");
        }
        if (!version.matches("\"[1-9][0-9]{0,18}\"")) {
          throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "사진 권리 버전 형식을 확인해 주세요.");
        }
        if (!("\"" + before.rightsVersion() + "\"").equals(version)) {
          throw new ApiException(HttpStatus.PRECONDITION_FAILED, "RESOURCE_VERSION_MISMATCH", "사진 권리 상태를 다시 확인해 주세요.");
        }
      }
      operation.accept(before);
      Asset after = find(city, photo);
      photos.audit(actor, city, action, audit(before), audit(after));
      return after;
    });
  }

  /** 원본·증빙 키와 내부 근거 문구를 제외하고 변경 전후 비교에 필요한 권리 정보와 공개 상태만 감사 이력에 남김. */
  private JsonNode audit(Asset a) {
    return json.createObjectNode().put("photoId", a.id()).put("rightsVersion", a.rightsVersion())
        .put("sourceKind", a.sourceKind()).put("workTitle", a.workTitle()).put("sourceUrl", a.sourceUrl())
        .put("creatorName", a.creatorName()).put("licenseName", a.licenseName()).put("licenseUrl", a.licenseUrl())
        .put("blockedAt", Objects.toString(a.blockedAt(), null))
        .put("rightsCheckedAt", Objects.toString(a.rightsCheckedAt(), null)).put("publiclyVisible", a.publiclyVisible());
  }

  /** 지정한 도시의 사진에 연결된 증빙 기록을 조회함. */
  public Items<Evidence> evidence(long city, long photo) {
    return new Items<>(photos.evidence(city, photo));
  }

  /** 증빙을 잠근 후 세션을 재확인하고 해당 사진의 증빙에 보존 설정을 일괄 적용함. */
  public Items<Evidence> hold(long city, long photo, HttpSession session, JsonNode body) {
    if (body == null || !body.isObject() || body.size() != 1 || !body.path("retentionHold").isBoolean()) {
      throw PhotoRights.invalid();
    }
    return transactions.execute(status -> {
      photos.lockEvidence(city, photo);
      AdminSession.requireActive(session, clock.instant());
      if (photos.hold(city, photo, body.get("retentionHold").asBoolean()) == 0) throw notFound();
      return evidence(city, photo);
    });
  }

  /** 사진에 등록된 원본 키로 비공개 원본 파일을 읽음. */
  public byte[] original(long city, long photo) {
    return files.read("originals", photos.originalKey(city, photo).orElseThrow(PhotoService::notFound));
  }

  /** 요청한 도시와 사진에 속한 증빙의 저장 키를 찾아 파일을 읽음. */
  public byte[] evidenceFile(long city, long photo, long id) {
    return files.read("evidence", photos.evidenceKey(city, photo, id).orElseThrow(PhotoService::notFound));
  }

  static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "사진 또는 증빙을 찾을 수 없어요.");
  }
}
