package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpSession;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/** 편집 중인 초안과 출처를 검증하고 외부 추천 결과를 저장하지 않은 상태로 반환함. */
@Service
@Profile("postgres")
public class ExperienceSuggestionService {
  private final DraftRepository drafts;
  private final SourceRepository sources;
  private final EditLockService locks;
  private final ExperienceSuggestionProvider provider;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
  private final Duration timeout;

  /**
   * 관리자 추천 요청의 기본 응답 대기 시간을 30초로 설정함.
   *
   * @param drafts 도시 초안과 게시 버전에 접근하는 저장소
   * @param sources 등록된 출처 문서를 조회할 저장소
   * @param locks 편집권 확인과 도시별 작업을 조율하는 서비스
   * @param provider 입력 자료로 대표 경험 후보를 생성할 제공자
   */
  @Autowired
  public ExperienceSuggestionService(DraftRepository drafts, SourceRepository sources,
      EditLockService locks, ExperienceSuggestionProvider provider) {
    this(drafts, sources, locks, provider, Duration.ofSeconds(30));
  }

  /**
   * 외부 제공자와 대기 시간을 지정해 대표 경험 추천 요청을 구성함.
   *
   * @param drafts 도시 초안과 게시 버전에 접근하는 저장소
   * @param sources 등록된 출처 문서를 조회할 저장소
   * @param locks 편집권 확인과 도시별 작업을 조율하는 서비스
   * @param provider 입력 자료로 대표 경험 후보를 생성할 제공자
   * @param timeout 추천 응답을 기다릴 최대 시간
   */
  public ExperienceSuggestionService(DraftRepository drafts, SourceRepository sources,
      EditLockService locks, ExperienceSuggestionProvider provider, Duration timeout) {
    this.drafts = drafts;
    this.sources = sources;
    this.locks = locks;
    this.provider = provider;
    this.timeout = timeout;
  }

  /**
   * 추천 응답을 기다리는 동안 다른 관리자의 안전정보 게시가 지연되지 않도록 편집권 확인 후 도시 행 잠금을 해제함.
   * 응답에는 요청 시점의 초안 버전을 담아 관리자가 그사이 바뀐 내용과 비교한 뒤 적용할 수 있게 함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @param request 기준 초안 ID와 편집 버전, 출처별 자료를 담은 요청 본문
   * @return 기준 버전과 미저장 경험 후보, 제공자의 경고 목록
   * @throws ApiException 편집권·입력 검증에 실패하거나 추천이 지연·실패하거나 응답 형식이 잘못된 경우
   * @see "docs/backend/api-v1.md §8 사진과 AI 입력"
   */
  public Response suggest(long cityId, long actorId, String token, HttpSession session, JsonNode request) {
    Input input = validateInput(request);
    locks.withLease(cityId, actorId, token, session, () -> {
      verifyDraftAndSources(cityId, input);
      return null;
    });

    // 외부 응답을 기다리는 동안 도시 행 잠금과 편집권 검사 트랜잭션을 유지하지 않음.
    JsonNode result = requestSuggestions(input.sources());
    return validateOutput(input, result);
  }

  /**
   * 요청한 초안 ID 및 편집 버전을 대조하고 전달받은 출처 문서가 모두 존재하는지 확인함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param input 형식 검증을 통과한 추천 입력
   * @throws ApiException 초안이 없거나 버전이 다르거나 등록되지 않은 출처가 있는 경우
   */
  private void verifyDraftAndSources(long cityId, Input input) {
    JsonNode draft = drafts.find(cityId).orElseThrow(() ->
        new ApiException(HttpStatus.NOT_FOUND, "DRAFT_NOT_FOUND", "초안을 찾을 수 없어요."));
    if (!draft.get("revisionId").asString().equals(input.revisionId())
        || !draft.get("editVersion").asString().equals(input.editVersion())) {
      throw new ApiException(HttpStatus.CONFLICT, "DRAFT_VERSION_MISMATCH", "초안이 변경되었습니다.");
    }
    for (int i = 0; i < input.sources().size(); i++) {
      if (sources.find(Long.parseLong(input.sources().get(i).sourceDocumentId())).isEmpty())
        throw invalid("/sources/" + i + "/sourceDocumentId");
    }
  }

  /**
   * 제공자 응답을 제한 시간까지 기다리며 시간 초과나 호출 스레드 중단 시 작업 취소를 요청함.
   *
   * @param inputs 등록 여부를 확인한 출처 ID와 자료 본문 목록
   * @return 제공자에게 받은 검증 전 추천 응답
   * @throws ApiException 대기 시간 초과, 실행 중단 또는 제공자 호출 실패 시
   */
  private JsonNode requestSuggestions(List<SourceInput> inputs) {
    Future<JsonNode> future = executor.submit(() -> provider.generate(inputs));
    try {
      return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException timedOut) {
      future.cancel(true);
      throw new ApiException(HttpStatus.GATEWAY_TIMEOUT, "AI_TIMEOUT", "AI 응답 시간이 초과되었습니다.");
    } catch (InterruptedException interrupted) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      throw upstream();
    } catch (ExecutionException failure) {
      if (failure.getCause() instanceof ApiException api && "AI_UPSTREAM_ERROR".equals(api.code())) throw api;
      throw upstream();
    }
  }

  /**
   * 초안 버전 형식과 출처 개수, 개별 본문 길이 및 전체 입력 길이를 검사함.
   *
   * @param request 초안 버전과 출처 1~5건을 지정한 추천 요청
   * @return 자료당 1만 자, 전체 3만 자 한도를 확인한 입력
   * @throws ApiException 형식 또는 출처 개수나 길이 제한을 위반한 경우
   */
  private Input validateInput(JsonNode request) {
    if (!fields(request, Set.of("expectedRevisionId", "expectedEditVersion", "sources"))) throw malformed();
    String revision = numeric(request.get("expectedRevisionId"), false);
    String version = numeric(request.get("expectedEditVersion"), true);
    JsonNode entries = request.get("sources");
    if (!entries.isArray() || entries.size() < 1 || entries.size() > 5) throw invalid("/sources");
    List<SourceInput> result = new ArrayList<>();
    int total = 0;
    for (int i = 0; i < entries.size(); i++) {
      JsonNode entry = entries.get(i);
      if (!fields(entry, Set.of("sourceDocumentId", "text"))) throw malformed();
      String id = numeric(entry.get("sourceDocumentId"), false);
      JsonNode text = entry.get("text");
      if (!text.isString() || text.asString().isBlank()) throw invalid("/sources/" + i + "/text");
      int length = text.asString().codePointCount(0, text.asString().length());
      if (length > 10_000) throw invalid("/sources/" + i + "/text");
      total += length;
      result.add(new SourceInput(id, text.asString()));
    }
    if (total > 30_000) throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "자료의 전체 길이를 확인해 주세요.");
    return new Input(revision, version, List.copyOf(result));
  }

  /**
   * 추천 수와 문구 길이를 확인하고 각 추천이 입력으로 받은 출처만 중복 없이 인용하는지 검사함.
   *
   * @param input 허용된 출처 ID와 기준 버전을 담은 요청
   * @param result 외부 제공자의 원본 응답
   * @return 출처와 문구를 검증한 최대 5개의 후보와 경고 목록
   * @throws ApiException 결과 형식이 다르거나 허용되지 않은 출처를 인용한 경우
   */
  private Response validateOutput(Input input, JsonNode result) {
    if (!fields(result, Set.of("experiences", "warnings")) || !result.get("experiences").isArray()
        || result.get("experiences").size() > 5 || !result.get("warnings").isArray()) throw invalidOutput();
    // 제공자가 입력에 없던 문서를 근거로 만들어 내지 못하도록 요청의 ID로 인용 범위를 제한함.
    Set<String> allowed = new HashSet<>();
    input.sources().forEach(s -> allowed.add(s.sourceDocumentId()));
    List<Experience> experiences = new ArrayList<>();
    for (JsonNode item : result.get("experiences")) {
      if (!fields(item, Set.of("title", "body", "sourceDocumentIds"))
          || !validText(item.get("title"), 200) || !validText(item.get("body"), 3000)
          || !item.get("sourceDocumentIds").isArray() || item.get("sourceDocumentIds").isEmpty()) throw invalidOutput();
      List<String> ids = new ArrayList<>();
      for (JsonNode id : item.get("sourceDocumentIds")) {
        if (!id.isString() || !allowed.contains(id.asString()) || ids.contains(id.asString())) throw invalidOutput();
        ids.add(id.asString());
      }
      experiences.add(new Experience(item.get("title").asString(), item.get("body").asString(), List.copyOf(ids)));
    }
    List<String> warnings = new ArrayList<>();
    for (JsonNode warning : result.get("warnings")) {
      if (!warning.isString()) throw invalidOutput();
      warnings.add(warning.asString());
    }
    return new Response(input.revisionId(), input.editVersion(), false, List.copyOf(experiences), List.copyOf(warnings));
  }

  /**
   * 입출력 계약에 없는 필드가 섞이거나 필수 필드가 빠졌는지 검사함.
   *
   * @param node 검사할 JSON 값
   * @param fields 기대하는 전체 필드 집합
   * @return 지정된 키만 모두 갖춘 객체이면 {@code true}
   */
  private static boolean fields(JsonNode node, Set<String> fields) {
    return node != null && node.isObject() && node.size() == fields.size() && fields.stream().allMatch(node::has);
  }

  /**
   * 저장할 수 없는 빈 추천 문구와 길이 제한 초과를 판별함.
   *
   * @param node 추천 제목 또는 본문
   * @param max 유니코드 코드 포인트 기준 최대 길이
   * @return 허용 길이 안에 있는 공백 아닌 문자열이면 {@code true}
   */
  private static boolean validText(JsonNode node, int max) {
    return node != null && node.isString() && !node.asString().isBlank()
        && node.asString().codePointCount(0, node.asString().length()) <= max;
  }

  /**
   * 숫자 문자열의 범위와 표기법을 확인하되 편집 버전에는 0을 허용함.
   *
   * @param node ID 또는 편집 버전을 담은 문자열 노드
   * @param zeroAllowed 편집 버전 값 {@code 0}을 허용할지 여부
   * @return 숫자 형식과 범위가 확인된 입력 문자열
   * @throws ApiException 숫자 문자열 표기나 범위가 잘못된 경우
   */
  private static String numeric(JsonNode node, boolean zeroAllowed) {
    if (node == null || !node.isString()) throw malformed();
    String value = node.asString();
    try {
      if (!value.matches(zeroAllowed ? "(0|[1-9][0-9]{0,18})" : "[1-9][0-9]{0,18}")) throw new NumberFormatException();
      Long.parseLong(value);
      return value;
    } catch (NumberFormatException bad) {
      throw malformed();
    }
  }

  /**
   * 추천 요청의 잘못된 구조와 식별자 형식을 알림.
   *
   * @return 400 요청 형식 오류
   */
  private static ApiException malformed() {
    return new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "요청을 확인해 주세요.");
  }

  /**
   * 추천에 사용할 수 없는 자료의 위치를 알림.
   *
   * @param path 위반한 입력을 가리키는 JSON Pointer
   * @return 입력 경로가 포함된 422 검증 오류
   */
  private static ApiException invalid(String path) {
    return ApiException.validation(path, "입력 자료를 확인해 주세요.");
  }

  /**
   * 제공자 응답이 추천 형식에 맞지 않는 경우를 구분함.
   *
   * @return 502 추천 결과 검증 오류
   */
  private static ApiException invalidOutput() {
    return new ApiException(HttpStatus.BAD_GATEWAY, "AI_INVALID_RESPONSE", "AI 응답 형식을 확인할 수 없습니다.");
  }

  /**
   * 외부 제공자의 내부 오류가 응답에 노출되지 않게 함.
   *
   * @return 502 추천 호출 실패 오류
   */
  private static ApiException upstream() {
    return new ApiException(HttpStatus.BAD_GATEWAY, "AI_UPSTREAM_ERROR", "AI 요청을 처리할 수 없습니다.");
  }

  /** 서비스 종료 시 진행 중인 추천 작업의 중단을 요청함. */
  @PreDestroy
  public void shutdown() {
    executor.shutdownNow();
  }

  /**
   * 추천 실행 전 검증을 마친 입력을 묶음.
   *
   * @param revisionId 자료를 준비한 초안 ID
   * @param editVersion 요청 시점의 편집 버전
   * @param sources 추천에 제공할 출처별 자료
   */
  private record Input(String revisionId, String editVersion, List<SourceInput> sources) {}
  /**
   * 추천 자료를 등록된 출처 문서와 연결함.
   *
   * @param sourceDocumentId 등록된 출처 ID
   * @param text 관리자가 입력한 자료 원문
   */
  public record SourceInput(String sourceDocumentId, String text) {}
  /**
   * 관리자가 채택 여부를 결정할 대표 경험 후보를 나타냄.
   *
   * @param title 추천 제목
   * @param body 추천 본문
   * @param sourceDocumentIds 이 후보가 인용한 요청 내 출처 ID 목록
   */
  public record Experience(String title, String body, List<String> sourceDocumentIds) {}
  /**
   * 추천의 기준이 된 초안 버전과 저장 여부를 추천 항목 및 경고와 함께 전달함.
   *
   * @param basedOnRevisionId 요청을 시작한 초안의 ID
   * @param basedOnEditVersion 추천에 사용한 초안의 편집 버전
   * @param persisted 자동 저장하지 않으므로 이 서비스에서는 항상 {@code false}
   * @param experiences 관리자의 검토가 필요한 추천 후보 목록
   * @param warnings 제공자가 반환한 주의 사항
   */
  public record Response(String basedOnRevisionId, String basedOnEditVersion, boolean persisted,
                         List<Experience> experiences, List<String> warnings) {}
}
