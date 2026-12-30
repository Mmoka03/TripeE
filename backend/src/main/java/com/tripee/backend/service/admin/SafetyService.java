package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.common.exception.Violation;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.EditLockRepository;
import com.tripee.backend.repository.admin.SafetyRepository;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** 도시 일반 초안을 유지하면서 공개 안전정보를 독립적으로 게시하고 변경 이력을 기록함. */
@Service
@Profile("postgres")
public class SafetyService {
  private final SafetyRepository safety;
  private final DraftRepository drafts;
  private final EditLockRepository cityLocks;
  private final DraftWriteValidator validator;
  private final PublicationValidator publication;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * 도시 단위의 안전정보 검증과 독립 게시 절차를 구성함.
   *
   * @param safety 현재 안전정보와 게시 이력을 조회하는 저장소
   * @param drafts 도시 초안과 게시 버전에 접근하는 저장소
   * @param cityLocks 일반 게시와 같은 도시 행을 잠그기 위한 저장소
   * @param validator 초안과 안전정보의 입력 형식 검증기
   * @param publication 게시 조건 및 확인 근거 검증기
   * @param transactions 잠금 획득부터 작업 완료까지의 트랜잭션 경계를 관리하는 템플릿
   * @param clock 세션 및 요청 시각을 판정할 서버 시계
   */
  public SafetyService(SafetyRepository safety, DraftRepository drafts, EditLockRepository cityLocks,
                       DraftWriteValidator validator, PublicationValidator publication,
                       TransactionTemplate transactions, Clock clock) {
    this.safety = safety;
    this.drafts = drafts;
    this.cityLocks = cityLocks;
    this.validator = validator;
    this.publication = publication;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * 최초 게시 전 상태까지 구분할 수 있도록 도시 ID와 공개 안전정보 버전을 ETag에 담음.
   *
   * @param cityId 처리 대상 도시 ID
   * @return 현재 공개 안전정보와 전용 ETag, 첫 게시 전에는 빈 상태와 그에 대응하는 ETag
   * @throws ApiException 지정한 도시가 없는 경우
   */
  public Versioned<JsonNode> current(long cityId) {
    JsonNode result = safety.current(cityId).orElseThrow(() ->
        new ApiException(HttpStatus.NOT_FOUND, "CITY_NOT_FOUND", "도시를 찾을 수 없어요."));
    String revision = result.get("revisionId").isNull() ? "empty" : result.get("revisionId").asString();
    return new Versioned<>(result, "\"safety-" + cityId + "-" + revision + "\"");
  }

  /**
   * 일반 게시와 안전정보 독립 게시가 서로의 변경을 덮어쓰지 않도록 같은 도시 행을 먼저 잠금.
   * 대기 중 달라질 수 있는 세션과 안전정보 ETag를 다시 확인하고 새 버전 검증과 감사 기록을 한 트랜잭션에서 처리함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param ifMatch 직전에 도시 안전정보를 조회할 때 받은 ETag
   * @param input 게시할 검토 상태와 안전 항목 전체
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 새 공개 안전정보와 갱신된 ETag
   * @throws ApiException 세션·버전이 유효하지 않거나 게시 검증에 실패한 경우
   * @see "docs/backend/api-v1.md §7 안전정보 독립 게시와 재검토"
   */
  public Versioned<JsonNode> publish(long cityId, long actorId, String ifMatch,
                                           JsonNode input, HttpSession session) {
    synchronized (session) {
      return transactions.execute(status -> {
        cityLocks.lockCity(cityId);
        AdminSession.requireActive(session, clock.instant());
        Versioned<JsonNode> beforeResponse = current(cityId);
        requireVersion(ifMatch, beforeResponse.version());
        if (input == null || input.isNull()) {
          throw ApiException.validation("", "안전정보를 입력해 주세요.");
        }
        validator.validateSafety(input);
        JsonNode before = beforeResponse.value();
        Long previous = before.get("revisionId").isNull() ? null : Long.parseLong(before.get("revisionId").asString());
        long newId = drafts.createPublishedSafety(cityId, actorId, previous, input);
        // 저장 시 확정한 출처 확인 정보로 게시 요건을 검사하고 실패하면 새 버전과 도시 참조를 함께 롤백함.
        Versioned<JsonNode> afterResponse = current(cityId);
        JsonNode after = afterResponse.value();
        List<Violation> violations = publication.validateSafety(after, before);
        if (!violations.isEmpty()) {
          throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "안전정보 게시 조건을 확인해 주세요.", violations);
        }
        drafts.auditSafety(cityId, actorId, newId, before, after);
        return afterResponse;
      });
    }
  }

  /**
   * 요청자가 검토한 버전과 현재 버전이 다르면 게시를 중단하고 최신 정보 조회를 요구함.
   *
   * @param ifMatch 요청에서 받은 안전정보 ETag
   * @param current 행 잠금 후 다시 조회한 안전정보의 ETag
   * @throws ApiException 요청 헤더가 없거나 잘못되었거나 공개본이 변경된 경우
   */
  static void requireVersion(String ifMatch, String current) {
    if (!IfMatch.requireStrong(ifMatch).equals(current)) {
      throw new ApiException(HttpStatus.PRECONDITION_FAILED, "SAFETY_VERSION_MISMATCH", "최신 안전정보를 다시 확인해 주세요.");
    }
  }
}
