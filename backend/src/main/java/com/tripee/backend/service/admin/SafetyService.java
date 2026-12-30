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

  /** 최초 게시 전 상태까지 구분할 수 있도록 도시 ID와 공개 안전정보 버전을 ETag에 담음. */
  public Versioned<JsonNode> current(long cityId) {
    JsonNode result = safety.current(cityId).orElseThrow(() ->
        new ApiException(HttpStatus.NOT_FOUND, "CITY_NOT_FOUND", "도시를 찾을 수 없어요."));
    String revision = result.get("revisionId").isNull() ? "empty" : result.get("revisionId").asString();
    return new Versioned<>(result, "\"safety-" + cityId + "-" + revision + "\"");
  }

  /** 도시 행 잠금 후 세션과 버전을 재확인하고 새 안전정보의 게시 검증과 감사 기록을 한 트랜잭션에서 처리함. */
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

  /** 요청자가 검토한 버전과 현재 버전이 다르면 게시를 중단하고 최신 정보 조회를 요구함. */
  static void requireVersion(String ifMatch, String current) {
    if (!IfMatch.requireStrong(ifMatch).equals(current)) {
      throw new ApiException(HttpStatus.PRECONDITION_FAILED, "SAFETY_VERSION_MISMATCH", "최신 안전정보를 다시 확인해 주세요.");
    }
  }
}
