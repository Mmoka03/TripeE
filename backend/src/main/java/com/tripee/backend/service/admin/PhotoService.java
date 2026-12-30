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

  /**
   * 도시 편집권과 독립적인 권리 검수에 공통 파일 저장소를 연결함.
   *
   * @param photos 사진·권리 이력 및 증빙 저장소
   * @param locks 편집권 확인과 도시별 작업을 조율하는 서비스
   * @param transactions 잠금 획득부터 작업 완료까지의 트랜잭션 경계를 관리하는 템플릿
   * @param json 요청·응답 JSON을 변환할 매퍼
   * @param clock 세션 및 요청 시각을 판정할 서버 시계
   * @param storage 가공 사진과 비공개 원본·증빙을 보관할 기준 경로
   */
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

  /**
   * 사진과 증빙 목록에 공통으로 사용하는 응답 형식임.
   *
   * @param <T> 목록에 담을 사진 또는 증빙의 타입
   * @param items 조회 결과가 없으면 빈 목록
   */
  public record Items<T>(List<T> items) {}

  /**
   * 편집권을 검증한 세션에 도시의 사진 목록을 제공함.
   *
   * @param city 사진이 속한 도시 ID
   * @param actor 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 도시 소유 사진과 권리 상태를 등록 ID 오름차순으로 정렬한 목록
   * @throws ApiException 현재 세션에서 편집권을 확인할 수 없는 경우
   */
  public Items<Asset> list(long city, long actor, String token, HttpSession session) {
    return locks.withLease(city, actor, token, session, () -> rights(city));
  }

  /**
   * 편집권을 획득하지 않아도 검수할 수 있도록 사진별 권리 상태를 조회함.
   *
   * @param city 사진이 속한 도시 ID
   * @return 도시 소유 자산의 권리 버전과 공개 상태 목록, 조회 결과가 없으면 빈 목록
   */
  public Items<Asset> rights(long city) {
    return new Items<>(photos.list(city));
  }

  /**
   * 파일 처리 전후로 편집권을 검증하고 등록에 실패하면 원본, 가공 이미지와 증빙을 정리함.
   *
   * @param city 사진이 속한 도시 ID
   * @param actor 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @param file 등록할 사진 원본
   * @param metadata 출처 유형, 이용 조건, 확인 여부를 포함한 사진 권리 정보
   * @param evidence 첨부할 권리 증빙 이미지, 생략하면 {@code null}
   * @return 등록 후 다시 조회한 사진과 최초 검수 상태
   * @throws ApiException 파일·권리 검증 또는 저장에 실패하거나 처리 중 편집권이 만료된 경우
   */
  public Asset upload(long city, long actor, String token, HttpSession session, MultipartFile file,
                      JsonNode metadata, MultipartFile evidence) {
    PhotoRights rights = PhotoRights.verified(metadata);
    locks.withLease(city, actor, token, session, () -> null);
    PhotoImageStore.Stored stored = images.save(file);
    String key = null;
    try {
      key = files.saveEvidence(evidence);
      String attachment = key;
      // 파일 처리 중 편집권이 바뀌었을 수 있으므로 DB 등록 직전에 다시 확인함.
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

  /**
   * 사진 처리 방식과 검수한 권리 정보를 한 시점의 기록으로 묶음.
   *
   * @param rights 검증을 마친 출처와 이용 조건
   * @param converted 원본을 보유하고 웹용 파일로 변환한 자산인지 여부
   * @return 검수 당시의 권리 정보와 사진 가공 내역을 담은 JSON
   */
  private JsonNode snapshot(PhotoRights rights, boolean converted) {
    tools.jackson.databind.node.ObjectNode snapshot = json.valueToTree(rights);
    return snapshot.put("processingNote",
        converted ? "원본 방향 보정·웹용 축소 및 JPEG 압축·메타데이터 제거, 화면 크롭" : "기존 서비스용 파일, 화면 크롭");
  }

  /**
   * 권리 버전을 미리 조회하지 않은 경우에도 긴급 차단을 허용함.
   *
   * @param city 사진이 속한 도시 ID
   * @param photo 해당 도시의 사진 ID
   * @param actor 로그인한 관리자 ID
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 공개 차단을 적용한 뒤의 사진 상태
   */
  public Asset block(long city, long photo, long actor, HttpSession session) {
    return change(city, photo, actor, session, null, "PHOTO_BLOCK", before -> photos.block(city, photo));
  }

  /**
   * 다른 권리 정보에 영향을 주지 않도록 저작자 이름만 정정함.
   *
   * @param city 사진이 속한 도시 ID
   * @param photo 해당 도시의 사진 ID
   * @param actor 로그인한 관리자 ID
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @param version 사진 권리 버전을 큰따옴표로 감싼 {@code If-Match} 헤더 값
   * @param body 새 저작자 이름만 포함하는 정정 요청
   * @return 정정 후의 저작자 표기와 갱신된 권리 버전
   * @throws ApiException 저작자 입력이 잘못되었거나 현재 권리 버전과 일치하지 않는 경우
   */
  public Asset correct(long city, long photo, long actor, HttpSession session, String version, JsonNode body) {
    String creator = PhotoRights.correction(body);
    return change(city, photo, actor, session, version, "PHOTO_CORRECT",
        before -> photos.correct(city, photo, creator));
  }

  /**
   * 직접 촬영 원본과 라이선스 변경 시 차단 여부를 확인한 뒤 검수 결과와 증빙을 함께 기록함.
   *
   * @param city 사진이 속한 도시 ID
   * @param photo 해당 도시의 사진 ID
   * @param actor 로그인한 관리자 ID
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @param version 사진 권리 버전을 큰따옴표로 감싼 {@code If-Match} 헤더 값
   * @param metadata 출처 유형, 이용 조건, 확인 여부를 포함한 사진 권리 정보
   * @param evidence 첨부할 권리 증빙 이미지, 생략하면 {@code null}
   * @return 권리 검수 기록을 추가한 뒤의 사진 상태, 기존 차단은 그대로 유지됨
   * @throws ApiException 권리 버전 불일치, 직접 촬영 원본 누락 또는 사전 차단이 필요한 변경인 경우
   */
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
      // 기존 검수 이력의 파일은 유지하고 이번 요청에서 첨부한 파일만 제거함.
      files.discard(key, failure);
      throw failure;
    }
  }

  /**
   * 차단된 사진에 검수 시각과 출처 유형이 모두 있어야 공개 차단을 해제함.
   *
   * @param city 사진이 속한 도시 ID
   * @param photo 해당 도시의 사진 ID
   * @param actor 로그인한 관리자 ID
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @param version 사진 권리 버전을 큰따옴표로 감싼 {@code If-Match} 헤더 값
   * @return 차단을 해제한 뒤 실제 공개 여부를 다시 계산한 사진 정보
   * @throws ApiException 최신 권리 버전이 아니거나 차단 후 필요한 검수를 마치지 않은 경우
   */
  public Asset release(long city, long photo, long actor, HttpSession session, String version) {
    return change(city, photo, actor, session, version, "PHOTO_RELEASE", before -> {
      if (before.blockedAt() == null || before.rightsCheckedAt() == null || before.sourceKind() == null) {
        throw new ApiException(HttpStatus.CONFLICT, "PHOTO_REVIEW_REQUIRED", "차단한 사진의 권리를 먼저 재검수해 주세요.");
      }
      photos.release(city, photo);
    });
  }

  /**
   * 해당 도시에 속한 사진의 현재 권리 상태를 조회함.
   *
   * @param city 사진이 속한 도시 ID
   * @param photo 해당 도시의 사진 ID
   * @return 변경 전후 비교에 사용할 사진 자산
   * @throws ApiException 해당 도시에서 사진을 찾을 수 없는 경우
   */
  private Asset find(long city, long photo) {
    return photos.find(city, photo).orElseThrow(PhotoService::notFound);
  }

  /**
   * 다른 검수자가 수정한 권리 정보를 덮어쓰지 않도록 사진을 잠근 뒤 세션과 사진별 권리 버전을 확인함.
   * 긴급 차단만 버전 검사에서 제외하며, 감사 기록에 실패하면 권리 변경도 함께 롤백함.
   *
   * @param city 사진이 속한 도시 ID
   * @param photo 해당 도시의 사진 ID
   * @param actor 로그인한 관리자 ID
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @param version 정정·검수·해제 대상의 권리 버전, 긴급 차단 시 {@code null}
   * @param action 감사 이력에 기록할 사진 변경 동작
   * @param operation 잠금과 검증을 마친 직후 변경 전 사진에 적용할 작업
   * @return 변경을 적용한 뒤 다시 조회한 사진 정보
   * @throws ApiException 세션·사진·권리 버전 또는 해당 동작의 선행 조건이 잘못된 경우
   * @see "docs/backend/api-v1.md §8 사진과 AI 입력"
   */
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

  /**
   * 원본·증빙 키와 내부 근거 문구를 제외하고 변경 전후 비교에 필요한 권리 정보와 공개 상태만 감사 이력에 남김.
   *
   * @param a 감사 이력을 생성할 시점의 사진 정보
   * @return 감사 대상 필드로만 구성한 변경 전 또는 변경 후 JSON
   */
  private JsonNode audit(Asset a) {
    return json.createObjectNode().put("photoId", a.id()).put("rightsVersion", a.rightsVersion())
        .put("sourceKind", a.sourceKind()).put("workTitle", a.workTitle()).put("sourceUrl", a.sourceUrl())
        .put("creatorName", a.creatorName()).put("licenseName", a.licenseName()).put("licenseUrl", a.licenseUrl())
        .put("blockedAt", Objects.toString(a.blockedAt(), null))
        .put("rightsCheckedAt", Objects.toString(a.rightsCheckedAt(), null)).put("publiclyVisible", a.publiclyVisible());
  }

  /**
   * 지정한 도시의 사진에 연결된 증빙 기록을 조회함.
   *
   * @param city 사진이 속한 도시 ID
   * @param photo 해당 도시의 사진 ID
   * @return 최근 검수 순으로 정렬한 기록과 증빙 첨부 여부, 기록이 없으면 빈 목록
   */
  public Items<Evidence> evidence(long city, long photo) {
    return new Items<>(photos.evidence(city, photo));
  }

  /**
   * 증빙을 잠근 후 세션을 재확인하고 해당 사진의 증빙에 보존 설정을 일괄 적용함.
   *
   * @param city 사진이 속한 도시 ID
   * @param photo 해당 도시의 사진 ID
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @param body 폐기 보류 여부를 나타내는 {@code retentionHold}만 포함한 요청
   * @return 설정이 반영된 사진별 증빙 목록
   * @throws ApiException 입력 형식이 잘못됐거나 세션이 유효하지 않거나 갱신할 증빙이 없는 경우
   */
  public Items<Evidence> hold(long city, long photo, HttpSession session, JsonNode body) {
    if (body == null || !body.isObject() || body.size() != 1 || !body.path("retentionHold").isBoolean()) {
      throw PhotoRights.invalid();
    }
    return transactions.execute(status -> {
      // 사진 삭제 후에도 남은 증빙의 자동 폐기와 보류 설정이 동시에 처리되지 않도록 잠금.
      photos.lockEvidence(city, photo);
      AdminSession.requireActive(session, clock.instant());
      if (photos.hold(city, photo, body.get("retentionHold").asBoolean()) == 0) throw notFound();
      return evidence(city, photo);
    });
  }

  /**
   * 사진에 등록된 원본 키로 비공개 원본 파일을 읽음.
   *
   * @param city 사진이 속한 도시 ID
   * @param photo 해당 도시의 사진 ID
   * @return 보관된 비공개 원본의 바이트
   * @throws ApiException 원본 키가 없거나 해당 파일을 읽을 수 없는 경우
   */
  public byte[] original(long city, long photo) {
    return files.read("originals", photos.originalKey(city, photo).orElseThrow(PhotoService::notFound));
  }

  /**
   * 요청한 도시와 사진에 속한 증빙의 저장 키를 찾아 파일을 읽음.
   *
   * @param city 사진이 속한 도시 ID
   * @param photo 해당 도시의 사진 ID
   * @param id 사진에 연결된 증빙 ID
   * @return 해당 검수 기록에 첨부된 이미지 바이트
   * @throws ApiException 증빙 또는 첨부 파일을 찾거나 읽을 수 없는 경우
   */
  public byte[] evidenceFile(long city, long photo, long id) {
    return files.read("evidence", photos.evidenceKey(city, photo, id).orElseThrow(PhotoService::notFound));
  }

  /**
   * 사진과 관련 파일의 존재 여부를 공통 조회 오류로 처리함.
   *
   * @return 404 사진 또는 증빙 조회 오류
   */
  static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "사진 또는 증빙을 찾을 수 없어요.");
  }
}
