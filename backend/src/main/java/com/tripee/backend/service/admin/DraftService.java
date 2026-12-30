package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.common.exception.Violation;
import com.tripee.backend.model.admin.CityModels;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SafetyRepository;
import jakarta.servlet.http.HttpSession;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** 편집권이 유효한 동안 도시 초안을 관리하고 미리보기와 실제 게시에 같은 검증 규칙을 적용함. */
@Service
@Profile("postgres")
public class DraftService {
  private final DraftRepository drafts;
  private final EditLockService locks;
  private final DraftWriteValidator validator;
  private final SafetyRepository safety;
  private final PublicationValidator publicationValidator;
  private final ObjectMapper json;
  private final AdminCityRepository cities;

  /**
   * 저장, 게시, 재검토에서 사용할 초안 저장소와 검증기를 연결함.
   *
   * @param drafts 도시 초안과 게시 버전에 접근하는 저장소
   * @param locks 편집권 확인과 도시별 작업을 조율하는 서비스
   * @param validator 초안과 안전정보의 입력 형식 검증기
   * @param safety 현재 안전정보와 게시 이력을 조회하는 저장소
   * @param publicationValidator 미리보기와 게시가 공유하는 게시 조건 검증기
   * @param json 요청·응답 JSON을 변환할 매퍼
   * @param cities 공개 전후의 도시 상태 조회 저장소
   */
  public DraftService(DraftRepository drafts, EditLockService locks, DraftWriteValidator validator,
                      SafetyRepository safety, PublicationValidator publicationValidator, ObjectMapper json,
                      AdminCityRepository cities) {
    this.drafts = drafts;
    this.locks = locks;
    this.validator = validator;
    this.safety = safety;
    this.publicationValidator = publicationValidator;
    this.json = json;
    this.cities = cities;
  }

  /**
   * 지정된 초안의 게시 가능 여부와 공개될 안전정보를 변경 없이 확인함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param expected 관리자가 확인한 초안 ID와 편집 버전
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 공개 예정 정보와 게시를 막는 항목 목록, 안전정보 충돌도 위반 항목에 포함함
   * @throws ApiException 편집권이 유효하지 않거나 요청한 초안 버전이 현재와 다른 경우
   */
  public Preview preview(long cityId, long actorId, String token, JsonNode expected, HttpSession session) {
    return locks.withLease(cityId, actorId, token, session, () -> evaluate(cityId, expected).preview());
  }

  /**
   * 공개 안전정보 ID는 충돌 응답에만 사용하므로 미리보기 본문과 분리해 보관함.
   *
   * @param preview 게시 가능 여부와 검증 결과
   * @param publicSafetyId 비교 시점의 공개 안전정보 ID, 최초 게시 전이면 {@code null}
   */
  private record Evaluation(Preview preview, String publicSafetyId) {}

  /**
   * 게시 전의 빈 버전과 실제 게시 버전을 구별함.
   *
   * @param current 현재 안전정보 조회 결과
   * @return 안전정보 버전 ID, 현재 공개본이 없으면 {@code null}
   */
  private static String publicSafetyId(JsonNode current) {
    JsonNode id = current.get("revisionId");
    return id.isNull() ? null : id.asString();
  }

  /**
   * 미리보기와 실제 게시가 같은 기준으로 판단하도록 요청한 초안 ID와 편집 버전을 확인함.
   * 초안 ETag는 독립 게시로 바뀌지 않으므로 안전정보를 수정했다면 기준 공개본도 따로 대조함.
   * 일반 콘텐츠만 수정했다면 다른 관리자가 먼저 게시한 최신 안전정보를 그대로 사용함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param expected 관리자가 확인한 초안 ID와 편집 버전
   * @return 게시 가능 여부와 위반 목록을 담은 미리보기 및 이때 비교한 공개 안전정보 ID
   * @throws ApiException 요청 형식이 잘못되었거나 현재 초안의 ID 또는 편집 버전이 다른 경우
   * @see "docs/backend/api-v1.md §7 안전정보 독립 게시와 재검토"
   */
  private Evaluation evaluate(long cityId, JsonNode expected) {
    JsonNode draft = current(cityId);
    if (!expected.isObject() || expected.size() != 2 || !expected.has("expectedRevisionId")
        || !expected.has("expectedEditVersion") || !expected.get("expectedRevisionId").isString()
        || !expected.get("expectedEditVersion").isString()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "초안 버전을 확인해 주세요.");
    }
    if (!expected.get("expectedRevisionId").equals(draft.get("revisionId"))
        || !expected.get("expectedEditVersion").equals(draft.get("editVersion"))) {
      throw new ApiException(HttpStatus.CONFLICT, "DRAFT_VERSION_MISMATCH", "초안이 변경되었습니다.");
    }
    JsonNode publishedSafety = safety.current(cityId).orElseThrow();
    JsonNode effective = publishedSafety;
    if (!draft.get("safetyDraft").isNull()) {
      ObjectNode modified = json.createObjectNode();
      modified.set("revisionId", draft.get("safetyDraft").get("revisionId"));
      modified.set("reviewState", draft.get("safetyDraft").get("reviewState"));
      modified.set("items", draft.get("safetyDraft").get("items"));
      // 아직 게시되지 않은 안전 초안에 이전 공개본의 게시자와 게시 시각이 표시되는 것을 막음.
      modified.putNull("publishedAt");
      modified.putNull("publishedBy");
      effective = modified;
    }
    ArrayList<Violation> violations = new ArrayList<>(publicationValidator.validate(draft, publishedSafety));
    if (!draft.get("safetyDraft").isNull()
        && !draft.get("baseSafetyRevisionId").equals(publishedSafety.get("revisionId"))) {
      violations.add(new Violation("/safetyDraft", "SAFETY_CHANGED", "안전정보를 다시 검토해 주세요."));
    }
    return new Evaluation(new Preview(Long.toString(cityId), draft.get("revisionId").asString(),
        draft.get("editVersion").asString(), effective, draft, violations.isEmpty(), violations), publicSafetyId(publishedSafety));
  }

  /**
   * 게시 직전에 재검증하여 초안 또는 안전정보 기준 버전 충돌은 409로, 게시 요건 미충족은 422로 알림.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param expected 관리자가 확인한 초안 ID와 편집 버전
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 갱신된 도시 상태와 게시 이력 조회에 사용할 버전 ID
   * @throws ApiException 편집권이 유효하지 않거나 초안·안전정보 버전이 충돌하거나 게시 요건이 미달인 경우
   */
  public Published publish(long cityId, long actorId, String token, JsonNode expected,
                           HttpSession session) {
    return locks.withLease(cityId, actorId, token, session, () -> {
      Evaluation evaluation = evaluate(cityId, expected);
      Preview preview = evaluation.preview();
      if (!preview.canPublish()) {
        // 다른 위반과 동시에 발생해도 재검토에 필요한 기준 버전과 현재 버전을 응답에 포함함.
        boolean safetyChanged = preview.violations().stream().anyMatch(v -> v.code().equals("SAFETY_CHANGED"));
        if (safetyChanged) {
          JsonNode base = preview.draft().get("baseSafetyRevisionId");
          throw ApiException.safetyChanged(base.isNull() ? null : base.asString(),
              evaluation.publicSafetyId(), preview.violations());
        }
        throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PUBLICATION_NOT_READY", "게시 조건을 확인해 주세요.", preview.violations());
      }
      long revisionId = drafts.publish(cityId, actorId, preview.draft(), preview.effectiveSafety());
      JsonNode result = json.valueToTree(cities.find(cityId));
      locks.forgetAfterCommit(cityId, session);
      return new Published(result, revisionId);
    });
  }

  /**
   * 게시 직후의 도시 상태와 이번에 확정한 게시 이력을 구분함.
   *
   * @param city 게시 후 관리자용 도시 정보
   * @param revisionId 방금 게시한 일반 콘텐츠의 버전 ID
   */
  public record Published(JsonNode city, long revisionId) {}

  /**
   * 관리자가 확인할 초안과 게시 시 적용할 안전정보, 게시를 막는 사유를 함께 전달함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param revisionId 검증 대상 초안 ID
   * @param editVersion 검증 대상 초안의 편집 버전
   * @param effectiveSafety 게시 시 적용할 안전정보
   * @param draft 현재 편집 중인 도시 초안
   * @param canPublish 모든 게시 조건을 통과하면 {@code true}
   * @param violations 게시 불가 사유와 항목 경로, 게시할 수 있으면 빈 목록
   */
  public record Preview(String cityId, String revisionId, String editVersion, JsonNode effectiveSafety,
                        JsonNode draft, boolean canPublish, List<Violation> violations) {}

  /**
   * 재검토 중 다른 관리자가 안전정보를 다시 게시한 경우 그 변경을 덮어쓰지 않도록 두 버전을 확인함.
   * 초안과 검토한 공개본이 그대로일 때만 일반 콘텐츠를 유지하며 안전정보와 검토 기준을 함께 갱신함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param input 초안 ID·편집 버전, 재검토한 안전 공개본 ID와 안전정보 본문
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 재검토가 반영된 초안과 다음 변경에 사용할 새 ETag
   * @throws ApiException 검토 중 초안이나 공개본이 바뀌었거나 안전정보 입력이 유효하지 않은 경우
   * @see "docs/backend/api-v1.md §7 안전정보 독립 게시와 재검토"
   */
  public Versioned<JsonNode> reviewSafety(long cityId, long actorId, String token, JsonNode input,
                                          HttpSession session) {
    return locks.withLease(cityId, actorId, token, session, () -> {
      if (!input.isObject() || input.size() != 4 || !input.has("expectedRevisionId")
          || !input.has("expectedEditVersion") || !input.has("reviewedPublicSafetyRevisionId")
          || !input.has("safety")) {
        throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "재검토 요청을 확인해 주세요.");
      }
      JsonNode before = current(cityId);
      if (!input.get("expectedRevisionId").equals(before.get("revisionId"))
          || !input.get("expectedEditVersion").equals(before.get("editVersion"))) {
        throw new ApiException(HttpStatus.CONFLICT, "DRAFT_VERSION_MISMATCH", "초안이 변경되었습니다.");
      }
      JsonNode currentSafety = safety.current(cityId).orElseThrow();
      JsonNode reviewed = input.get("reviewedPublicSafetyRevisionId");
      Long reviewedId = reviewed.isNull() ? null : DraftWriteValidator.id(reviewed, "/reviewedPublicSafetyRevisionId");
      if (!reviewed.equals(currentSafety.get("revisionId"))) {
        throw ApiException.safetyChanged(reviewed.isNull() ? null : reviewed.asString(),
            publicSafetyId(currentSafety), List.of());
      }
      if (input.get("safety").isNull()) {
        throw ApiException.validation("/safety", "안전정보를 입력해 주세요.");
      }
      validator.validateSafety(input.get("safety"), "/safety");
      drafts.reviewSafety(cityId, actorId, before, input.get("safety"), reviewedId);
      return versioned(current(cityId));
    });
  }

  /**
   * 오래된 화면에서 저장한 내용이 최신 수정을 덮어쓰지 않도록 초안 ETag를 대조함.
   * 게시본이 없는 준비 중 도시는 지도에 초안의 이름과 좌표를 사용하므로 두 정보가 사라지는 변경을 막음.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param ifMatch 직전 초안 조회 또는 저장 결과의 ETag
   * @param input 모든 배열과 안전정보 수정 여부를 포함한 전체 초안
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 저장 후 다시 읽은 초안과 갱신된 ETag
   * @throws ApiException 편집권·버전 또는 저장 요건을 충족하지 못한 경우
   * @see "docs/backend/api-v1.md §6 초안 저장 계약"
   */
  public Versioned<JsonNode> replace(long cityId, long actorId, String token, String ifMatch,
                                           JsonNode input, HttpSession session) {
    return locks.withLease(cityId, actorId, token, session, () -> {
      JsonNode before = current(cityId);
      checkMatch(before, ifMatch);
      validator.validate(input);
      if (input.get("nameKo").isNull() || input.get("nameEn").isNull() || input.get("coordinates").isNull()) {
        CityModels.City city = cities.find(cityId);
        if ("PREPARING".equals(city.visibility()) && city.publishedRevisionId() == null) {
          throw new ApiException(HttpStatus.CONFLICT, "PREPARING_REQUIRES_REVISION",
              "준비 중인 도시의 이름과 좌표를 유지하거나 먼저 비공개로 전환해 주세요.");
        }
      }
      drafts.replace(cityId, actorId, before, input);
      return versioned(current(cityId));
    });
  }

  /**
   * 현재 세션의 편집권을 확인하고 초안과 해당 시점의 ETag를 조회함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 마지막으로 저장된 초안과 해당 편집 버전의 ETag
   * @throws ApiException 유효한 편집권이나 조회할 초안이 없는 경우
   */
  public Versioned<JsonNode> find(long cityId, long actorId, String token, HttpSession session) {
    return locks.withLease(cityId, actorId, token, session, () -> {
      return versioned(current(cityId));
    });
  }

  /**
   * 편집권을 확인한 뒤 새 초안을 만들고 저장된 내용과 버전을 다시 읽음.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 현재 게시본을 복사한 초안과 첫 편집에 사용할 ETag
   * @throws ApiException 초안이 이미 존재하거나 복사할 게시본이 없는 경우
   */
  public Versioned<JsonNode> create(long cityId, long actorId, String token, HttpSession session) {
    return locks.withLease(cityId, actorId, token, session, () -> {
      drafts.create(cityId, actorId);
      return versioned(current(cityId));
    });
  }

  /**
   * 조회한 이후에 수정된 초안이 폐기되지 않도록 현재 ETag를 대조함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param ifMatch 폐기하려는 초안의 ETag
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @throws ApiException 초안이 변경됐거나 폐기하면 준비 중 도시의 표시 정보가 사라지는 경우
   */
  public void discard(long cityId, long actorId, String token, String ifMatch, HttpSession session) {
    locks.withLease(cityId, actorId, token, session, () -> {
      JsonNode current = current(cityId);
      checkMatch(current, ifMatch);
      drafts.discard(cityId, actorId, current);
      return null;
    });
  }

  /**
   * 해당 도시의 편집 대상 초안이 존재하는지 확인함.
   *
   * @param cityId 처리 대상 도시 ID
   * @return 현재 도시에서 참조하는 초안 본문
   * @throws ApiException 해당 도시에 초안이 없는 경우
   */
  private JsonNode current(long cityId) {
    return drafts.find(cityId).orElseThrow(() ->
        new ApiException(HttpStatus.NOT_FOUND, "DRAFT_NOT_FOUND", "초안을 찾을 수 없어요."));
  }

  /**
   * 초안이 교체되거나 같은 초안이 수정된 경우를 모두 구분하도록 두 버전 값을 조합함.
   *
   * @param draft 현재 편집 중인 도시 초안
   * @return 초안 ID와 편집 버전을 모두 포함한 강한 ETag
   */
  private static String etag(JsonNode draft) {
    return "\"draft-" + draft.get("revisionId").asString() + "-" + draft.get("editVersion").asString() + "\"";
  }

  /**
   * 단일 강한 ETag를 요구하고 현재 초안과 다르면 조건부 요청을 거부함.
   *
   * @param draft 현재 편집 중인 도시 초안
   * @param value 관리자가 제출한 {@code If-Match} 헤더
   * @throws ApiException 헤더가 누락되었거나 형식 또는 현재 버전과 일치하지 않는 경우
   */
  private static void checkMatch(JsonNode draft, String value) {
    String supplied = IfMatch.requireStrong(value);
    if (!etag(draft).equals(supplied)) {
      throw new ApiException(HttpStatus.PRECONDITION_FAILED, "RESOURCE_VERSION_MISMATCH", "초안이 변경되었습니다.");
    }
  }

  /**
   * 초안 본문과 같은 시점의 버전을 한 응답으로 묶음.
   *
   * @param draft 현재 편집 중인 도시 초안
   * @return 초안과 해당 본문에서 계산한 ETag
   */
  private static Versioned<JsonNode> versioned(JsonNode draft) {
    return new Versioned<>(draft, etag(draft));
  }
}
