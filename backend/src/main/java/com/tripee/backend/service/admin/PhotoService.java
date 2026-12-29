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

  public Items<Asset> list(long city, long actor, String token, HttpSession session) {
    return locks.withLease(city, actor, token, session, () -> rights(city));
  }

  public Items<Asset> rights(long city) {
    return new Items<>(photos.list(city));
  }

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

  private JsonNode snapshot(PhotoRights rights, boolean converted) {
    tools.jackson.databind.node.ObjectNode snapshot = json.valueToTree(rights);
    return snapshot.put("processingNote",
        converted ? "원본 방향 보정·웹용 축소 및 JPEG 압축·메타데이터 제거, 화면 크롭" : "기존 서비스용 파일, 화면 크롭");
  }

  public Asset block(long city, long photo, long actor, HttpSession session) {
    return change(city, photo, actor, session, null, "PHOTO_BLOCK", before -> photos.block(city, photo));
  }

  public Asset correct(long city, long photo, long actor, HttpSession session, String version, JsonNode body) {
    String creator = PhotoRights.correction(body);
    return change(city, photo, actor, session, version, "PHOTO_CORRECT",
        before -> photos.correct(city, photo, creator));
  }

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

  // 원본·증빙 키와 내부 근거 문구는 영구 감사 이력에 복제하지 않음.
  private JsonNode audit(Asset a) {
    return json.createObjectNode().put("photoId", a.id()).put("rightsVersion", a.rightsVersion())
        .put("sourceKind", a.sourceKind()).put("workTitle", a.workTitle()).put("sourceUrl", a.sourceUrl())
        .put("creatorName", a.creatorName()).put("licenseName", a.licenseName()).put("licenseUrl", a.licenseUrl())
        .put("blockedAt", Objects.toString(a.blockedAt(), null))
        .put("rightsCheckedAt", Objects.toString(a.rightsCheckedAt(), null)).put("publiclyVisible", a.publiclyVisible());
  }

  public Items<Evidence> evidence(long city, long photo) {
    return new Items<>(photos.evidence(city, photo));
  }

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

  public byte[] original(long city, long photo) {
    return files.read("originals", photos.originalKey(city, photo).orElseThrow(PhotoService::notFound));
  }

  public byte[] evidenceFile(long city, long photo, long id) {
    return files.read("evidence", photos.evidenceKey(city, photo, id).orElseThrow(PhotoService::notFound));
  }

  static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "사진 또는 증빙을 찾을 수 없어요.");
  }
}
