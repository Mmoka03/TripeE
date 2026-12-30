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
  /** 도시 단위 게시본과 구분하여 전국 공지를 조회하고 잠글 대상 국가 코드임. */
  private static final String COUNTRY = "JP";
  private final SafetyRepository safety;
  private final DraftRepository drafts;
  private final DraftWriteValidator validator;
  private final PublicationValidator publication;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * 일본 전국 공지를 독립 게시할 때 사용할 검증 및 저장 절차를 구성함.
   *
   * @param safety 현재 안전정보와 게시 이력을 조회하는 저장소
   * @param drafts 도시 초안과 게시 버전에 접근하는 저장소
   * @param validator 초안과 안전정보의 입력 형식 검증기
   * @param publication 게시 조건 및 확인 근거 검증기
   * @param transactions 잠금 획득부터 작업 완료까지의 트랜잭션 경계를 관리하는 템플릿
   * @param clock 세션 및 요청 시각을 판정할 서버 시계
   */
  public CountrySafetyService(SafetyRepository safety, DraftRepository drafts,
      DraftWriteValidator validator, PublicationValidator publication, TransactionTemplate transactions, Clock clock) {
    this.safety = safety;
    this.drafts = drafts;
    this.validator = validator;
    this.publication = publication;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * 게시 전 상태와 게시된 버전을 구별할 수 있는 국가별 ETag를 만듦.
   *
   * @return 현재 일본 공지와 국가 단위 ETag, 첫 게시 전에는 빈 버전에 대한 ETag
   * @throws ApiException 일본 국가 데이터를 찾을 수 없는 경우
   */
  public Versioned<JsonNode> current() {
    JsonNode value = safety.currentForCountry(COUNTRY).orElseThrow(CountrySafetyService::missing);
    JsonNode revision = value.get("revisionId");
    return new Versioned<>(value, "\"safety-JP-" + (revision.isNull() ? "empty" : revision.asString()) + "\"");
  }

  /**
   * 일본 공지에 속한 버전만 조회하고 찾을 수 없으면 404로 처리함.
   *
   * @param id 조회할 국가 안전정보 버전 ID
   * @return 해당 시점에 게시한 일본 전국 공지
   * @throws ApiException 일본에 속하는 게시 완료 버전이 없는 경우
   */
  public JsonNode revision(long id) {
    return safety.countryRevision(COUNTRY, id).orElseThrow(CountrySafetyService::missing);
  }

  /**
   * 국가 행을 잠근 뒤 세션과 버전을 재확인하고 전국 공지 범위와 게시 조건을 충족해야 변경을 확정함.
   *
   * @param actor 로그인한 관리자 ID
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @param ifMatch 전국 공지를 조회할 때 받은 국가 단위 ETag
   * @param input 검토 상태와 전국에 적용할 안전 항목 전체
   * @return 게시 후 다시 조회한 전국 공지와 새 ETag
   * @throws ApiException 세션·버전이 유효하지 않거나 전국 적용 범위 또는 게시 조건을 충족하지 못한 경우
   */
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
        // 검수자와 확인 시각이 반영된 최종 상태를 검사해 위반이 있으면 새 버전도 함께 롤백함.
        Versioned<JsonNode> after = current();
        List<Violation> violations = publication.validateSafety(after.value(), before.value());
        if (!violations.isEmpty()) throw invalid(violations.getFirst().message());
        return after;
      });
    }
  }

  /**
   * 전국 공지의 게시 요건 위반을 알림.
   *
   * @param detail 게시할 수 없는 사유
   * @return 422 검증 오류
   */
  private static ApiException invalid(String detail) {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", detail);
  }

  /**
   * 해당 국가나 게시 버전이 없는 경우의 조회 실패를 표현함.
   *
   * @return 404 전국 공지 조회 오류
   */
  private static ApiException missing() {
    return new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "일본 전국 공지 또는 버전을 찾을 수 없어요.");
  }
}
