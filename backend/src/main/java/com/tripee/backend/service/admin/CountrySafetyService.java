package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.common.exception.Violation;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SafetyRepository;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** 일본 전역에 적용되는 안전 공지의 게시 버전과 검증 절차를 관리함. */
@Service
@Profile("postgres")
public class CountrySafetyService {
  private static final String COUNTRY = "JP";
  private final SafetyRepository safety;
  private final DraftRepository drafts;
  private final DraftWriteValidator validator;
  private final PublicationValidator publication;
  private final TransactionTemplate transactions;
  private final Clock clock;

  public CountrySafetyService(SafetyRepository safety, DraftRepository drafts,
      DraftWriteValidator validator, PublicationValidator publication, TransactionTemplate transactions, Clock clock) {
    this.safety = safety;
    this.drafts = drafts;
    this.validator = validator;
    this.publication = publication;
    this.transactions = transactions;
    this.clock = clock;
  }

  /** 게시 전 상태와 게시된 버전을 구별할 수 있는 국가별 ETag를 만듦. */
  public Versioned<JsonNode> current() {
    JsonNode value = safety.currentForCountry(COUNTRY).orElseThrow(CountrySafetyService::missing);
    JsonNode revision = value.get("revisionId");
    return new Versioned<>(value, "\"safety-JP-" + (revision.isNull() ? "empty" : revision.asString()) + "\"");
  }

  /** 일본 공지에 속한 버전만 조회하고 찾을 수 없으면 404로 처리함. */
  public JsonNode revision(long id) {
    return safety.countryRevision(COUNTRY, id).orElseThrow(CountrySafetyService::missing);
  }

  /** 국가 행을 잠근 뒤 세션과 버전을 재확인하고 전국 공지 범위와 게시 조건을 충족해야 변경을 확정함. */
  public Versioned<JsonNode> publish(long actor, HttpSession session, String ifMatch, JsonNode input) {
    AdminSession.requireActive(session, clock.instant());
    synchronized (session) {
      return transactions.execute(status -> {
        long country = safety.lockCountry(COUNTRY).orElseThrow(CountrySafetyService::missing);
        AdminSession.requireActive(session, clock.instant());
        Versioned<JsonNode> before = current();
        SafetyService.requireVersion(ifMatch, before.version());
        if (input == null || !input.isObject()) throw invalid("안전정보를 입력해 주세요.");
        validator.validateSafety(input);
        for (JsonNode item : input.get("items")) {
          if (!"COUNTRY_WIDE".equals(item.path("scopeType").asString(""))
              || !"WHOLE_CITY".equals(item.path("cityCoverage").asString(""))) {
            throw invalid("원문이 일본 전역을 대상으로 하는 공지만 전국에 게시할 수 있어요.");
          }
        }
        JsonNode previous = before.value().get("revisionId");
        drafts.createPublishedCountrySafety(country, actor, previous.isNull() ? null : Long.valueOf(previous.asString()), input);
        Versioned<JsonNode> after = current();
        List<Violation> violations = publication.validateSafety(after.value(), before.value());
        if (!violations.isEmpty()) throw invalid(violations.getFirst().message());
        return after;
      });
    }
  }

  private static ApiException invalid(String detail) {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", detail);
  }

  private static ApiException missing() {
    return new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "일본 전국 공지 또는 버전을 찾을 수 없어요.");
  }
}
