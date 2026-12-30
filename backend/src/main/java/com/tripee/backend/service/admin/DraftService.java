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

  /** 지정된 초안의 게시 가능 여부와 공개될 안전정보를 변경 없이 확인함. */
  public Preview preview(long cityId, long actorId, String token, JsonNode expected, HttpSession session) {
    return locks.withLease(cityId, actorId, token, session, () -> evaluate(cityId, expected).preview());
  }

  // 공개 버전 ID는 충돌 응답에만 사용하며 미리보기 계약에는 포함하지 않는다.
  private record Evaluation(Preview preview, String publicSafetyId) {}

  private static String publicSafetyId(JsonNode current) {
    JsonNode id = current.get("revisionId");
    return id.isNull() ? null : id.asString();
  }

  /** 초안 ID와 편집 버전을 확인하고 안전정보 초안이 참조한 공개본이 바뀌었으면 충돌을 기록함. */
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

  /** 게시 직전에 재검증하여 초안 또는 안전정보 기준 버전 충돌은 409로, 게시 요건 미충족은 422로 알림. */
  public Published publish(long cityId, long actorId, String token, JsonNode expected,
                           HttpSession session) {
    return locks.withLease(cityId, actorId, token, session, () -> {
      Evaluation evaluation = evaluate(cityId, expected);
      Preview preview = evaluation.preview();
      if (!preview.canPublish()) {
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

  public record Published(JsonNode city, long revisionId) {}

  /** 관리자가 확인할 초안과 게시 시 적용할 안전정보, 게시를 막는 사유를 함께 전달함. */
  public record Preview(String cityId, String revisionId, String editVersion, JsonNode effectiveSafety,
                        JsonNode draft, boolean canPublish, List<Violation> violations) {}

  /** 초안과 재검토한 공개본 버전이 모두 일치할 때 일반 콘텐츠를 유지하며 안전정보를 갱신함. */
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

  /** ETag를 대조하고 게시본이 없는 준비 중 도시의 이름과 좌표가 사라지지 않도록 검사함. */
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

  /** 현재 세션의 편집권을 확인하고 초안과 해당 시점의 ETag를 조회함. */
  public Versioned<JsonNode> find(long cityId, long actorId, String token, HttpSession session) {
    return locks.withLease(cityId, actorId, token, session, () -> {
      return versioned(current(cityId));
    });
  }

  /** 편집권을 확인한 뒤 새 초안을 만들고 저장된 내용과 버전을 다시 읽음. */
  public Versioned<JsonNode> create(long cityId, long actorId, String token, HttpSession session) {
    return locks.withLease(cityId, actorId, token, session, () -> {
      drafts.create(cityId, actorId);
      return versioned(current(cityId));
    });
  }

  /** 조회한 이후에 수정된 초안이 폐기되지 않도록 현재 ETag를 대조함. */
  public void discard(long cityId, long actorId, String token, String ifMatch, HttpSession session) {
    locks.withLease(cityId, actorId, token, session, () -> {
      JsonNode current = current(cityId);
      checkMatch(current, ifMatch);
      drafts.discard(cityId, actorId, current);
      return null;
    });
  }

  private JsonNode current(long cityId) {
    return drafts.find(cityId).orElseThrow(() ->
        new ApiException(HttpStatus.NOT_FOUND, "DRAFT_NOT_FOUND", "초안을 찾을 수 없어요."));
  }

  /** 초안이 교체되거나 같은 초안이 수정된 경우를 모두 구분하도록 두 버전 값을 조합함. */
  private static String etag(JsonNode draft) {
    return "\"draft-" + draft.get("revisionId").asString() + "-" + draft.get("editVersion").asString() + "\"";
  }

  /** 단일 강한 ETag를 요구하고 현재 초안과 다르면 조건부 요청을 거부함. */
  private static void checkMatch(JsonNode draft, String value) {
    String supplied = IfMatch.requireStrong(value);
    if (!etag(draft).equals(supplied)) {
      throw new ApiException(HttpStatus.PRECONDITION_FAILED, "RESOURCE_VERSION_MISMATCH", "초안이 변경되었습니다.");
    }
  }

  private static Versioned<JsonNode> versioned(JsonNode draft) {
    return new Versioned<>(draft, etag(draft));
  }
}
