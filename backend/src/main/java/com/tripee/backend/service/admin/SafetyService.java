package com.tripee.backend.service.admin;

import com.tripee.backend.repository.admin.SafetyRepository;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.EditLockRepository;
import com.tripee.backend.common.exception.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import com.tripee.backend.model.admin.Versioned;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpSession;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;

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

  public Versioned<JsonNode> current(long cityId) {
    JsonNode result = safety.current(cityId).orElseThrow(() ->
        new ApiException(HttpStatus.NOT_FOUND, "CITY_NOT_FOUND", "도시를 찾을 수 없어요."));
    String revision = result.get("revisionId").isNull() ? "empty" : result.get("revisionId").asString();
    return new Versioned<>(result, "\"safety-" + cityId + "-" + revision + "\"");
  }

  public Versioned<JsonNode> publish(long cityId, long actorId, String ifMatch,
                                           JsonNode input, HttpSession session) {
    synchronized (session) {
      return transactions.execute(status -> {
        cityLocks.lockCity(cityId);
        AdminSession.requireActive(session, clock.instant());
        var beforeResponse = current(cityId);
        requireVersion(ifMatch, beforeResponse.version());
        if (input == null || input.isNull()) {
          throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "안전정보를 입력해 주세요.");
        }
        validator.validateSafety(input);
        JsonNode before = beforeResponse.value();
        Long previous = before.get("revisionId").isNull() ? null : Long.parseLong(before.get("revisionId").asString());
        long newId = drafts.createPublishedSafety(cityId, actorId, previous, input);
        var afterResponse = current(cityId);
        JsonNode after = afterResponse.value();
        var violations = publication.validateSafety(after, before);
        if (!violations.isEmpty()) {
          throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", violations.getFirst().message());
        }
        drafts.auditSafety(cityId, actorId, newId, before, after);
        return afterResponse;
      });
    }
  }

  static void requireVersion(String ifMatch, String current) {
    if (ifMatch == null) throw new ApiException(HttpStatus.PRECONDITION_REQUIRED, "PRECONDITION_REQUIRED", "If-Match가 필요합니다.");
    if (!ifMatch.matches("\"[^\"\\r\\n]+\"")) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "If-Match 형식을 확인해 주세요.");
    }
    if (!ifMatch.equals(current)) {
      throw new ApiException(HttpStatus.PRECONDITION_FAILED, "SAFETY_VERSION_MISMATCH", "최신 안전정보를 다시 확인해 주세요.");
    }
  }
}
