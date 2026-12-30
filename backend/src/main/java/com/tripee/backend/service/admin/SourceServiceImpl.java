package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.common.exception.Violation;
import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.repository.admin.SourceRepository.Source;
import java.util.ArrayList;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 출처 문서의 주소, 발행 기관과 분류를 검증하고 검색 조건에 맞춘 페이지를 구성함. */
@Service
@Profile("postgres")
public class SourceServiceImpl implements SourceService {
  /** 출처를 발행한 주체의 유형으로 기관 자료의 발행처 필수 여부를 판단함. */
  private static final Set<String> PUBLISHERS =
      Set.of("GOVERNMENT", "TOURISM", "OPERATOR", "MEDIA", "INDIVIDUAL", "OTHER", "UNKNOWN");
  /** 발행 주체와 별개로 원문을 확인한 매체를 분류함. */
  private static final Set<String> CHANNELS = Set.of("WEBSITE", "SNS", "OTHER", "UNKNOWN");
  /** 출처 등록 시 클라이언트가 지정할 수 있는 필드임. 문서 ID와 등록 시각은 DB가 부여함. */
  private static final Set<String> FIELDS =
      Set.of("url", "title", "publisher", "publisherType", "channel", "sourcePublishedAt");
  private final SourceRepository sources;
  private final CursorCodec cursors;

  /**
   * 출처 등록과 조건별 커서 조회를 구성함.
   *
   * @param sources 등록된 출처 문서를 조회할 저장소
   * @param json 검색 커서를 변환할 매퍼
   */
  public SourceServiceImpl(SourceRepository sources, ObjectMapper json) {
    this.sources = sources;
    this.cursors = new CursorCodec(json);
  }

  /**
   * 입력 형식과 발행 시각을 검사하고 기관 자료에는 발행처 이름을 요구함.
   *
   * @param input 원문 주소, 제목, 발행처 및 선택적 문서 분류와 발행 시각
   * @return 등록된 문서 ID와 저장한 출처 정보
   * @throws ApiException 요청 구조, URL, 분류, 발행 정보 또는 길이 조건이 잘못된 경우
   */
  public Source create(JsonNode input) {
    if (input == null || !input.isObject() || !FIELDS.containsAll(input.propertyNames())
        || !input.has("url") || !input.has("title")
        || !input.has("publisher") || !input.get("url").isString() || !input.get("title").isString()
        || !(input.get("publisher").isString() || input.get("publisher").isNull())) {
      throw error(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
    }
    String url = input.get("url").asString();
    String title = input.get("title").asString();
    String publisher = input.get("publisher").isNull() ? null : input.get("publisher").asString();
    String publisherType = classification(input, "publisherType", PUBLISHERS);
    String channel = classification(input, "channel", CHANNELS);
    Instant sourcePublishedAt = null;
    if (input.hasNonNull("sourcePublishedAt")) {
      JsonNode value = input.get("sourcePublishedAt");
      if (!value.isString()) throw error(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
      try {
        sourcePublishedAt = OffsetDateTime.parse(value.asString()).toInstant();
      } catch (DateTimeParseException invalidDate) {
        throw error(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED");
      }
    }
    List<Violation> violations = new ArrayList<>();
    if (!HttpUrl.isValid(url)) {
      violations.add(new Violation("/url", "INVALID_VALUE", "유효한 HTTP(S) 출처 URL을 입력해 주세요."));
    }
    if (title.isBlank() || title.codePointCount(0, title.length()) > 500)
      violations.add(new Violation("/title", "INVALID_VALUE", "공백이 아닌 500자 이하 제목을 입력해 주세요."));
    if (publisher != null && (publisher.isBlank() || publisher.codePointCount(0, publisher.length()) > 200))
      violations.add(new Violation("/publisher", "INVALID_VALUE", "발행처는 null 또는 공백이 아닌 200자 이하로 입력해 주세요."));
    // 기관 자료를 안전정보의 근거로 검토할 수 있도록 발행 주체를 반드시 남김.
    if (publisher == null && Set.of("GOVERNMENT", "TOURISM", "OPERATOR").contains(publisherType))
      violations.add(new Violation("/publisher", "INVALID_VALUE", "기관의 발행처를 입력해 주세요."));
    if (!violations.isEmpty())
      throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "출처 요청을 확인해 주세요.", violations);
    return sources.create(url, title, publisher, publisherType, channel, sourcePublishedAt);
  }

  /**
   * 분류가 생략되면 미분류로 처리하고 명시한 값은 허용 목록과 대조함.
   *
   * @param input 분류가 포함될 수 있는 출처 요청
   * @param field 발행처 유형 또는 채널 필드명
   * @param allowed 해당 필드가 허용하는 분류 코드
   * @return 확인한 분류 코드, 생략한 경우 {@code UNKNOWN}
   */
  private static String classification(JsonNode input, String field, Set<String> allowed) {
    if (!input.has(field)) return "UNKNOWN";
    JsonNode value = input.get(field);
    if (!value.isString()) throw error(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
    if (!allowed.contains(value.asString())) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED");
    return value.asString();
  }

  /**
   * 출처 ID 형식을 검사한 뒤 해당 문서가 없으면 404로 처리함.
   *
   * @param id 출처 문서의 문자열 ID
   * @return 해당 ID에 저장된 출처 메타데이터
   * @throws ApiException 출처 ID 형식이 잘못되었거나 등록한 문서가 없는 경우
   */
  public Source find(String id) {
    return sources.find(parseId(id)).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND"));
  }

  /**
   * 공백을 정리한 검색어가 커서와 같은지 확인하고 다음 결과가 있을 때만 커서를 발급함.
   *
   * @param cursor 이전 응답의 다음 페이지 커서, 최초 조회 시 {@code null}
   * @param limit 페이지당 결과 수로 1~100까지 허용함
   * @param q 선택 검색어로 최대 100자까지 허용함
   * @return 현재 페이지의 출처와 뒤에 결과가 있을 때만 발급한 커서
   * @throws ApiException 조회 범위가 잘못됐거나 커서가 현재 검색 조건과 일치하지 않는 경우
   */
  public Page list(String cursor, int limit, String q) {
    if (limit < 1 || limit > 100 || (q != null && q.codePointCount(0, q.length()) > 100)) {
      throw error(HttpStatus.BAD_REQUEST, "INVALID_QUERY");
    }
    String query = q == null ? "" : q.strip();
    Long before = null;
    if (cursor != null) {
      try {
        SourceService.Cursor parsed = cursors.decode(cursor, Cursor.class);
        if (!query.equals(parsed.query()) || parsed.before() <= 0) throw new IllegalArgumentException();
        before = parsed.before();
      } catch (RuntimeException invalid) {
        throw error(HttpStatus.BAD_REQUEST, "INVALID_QUERY");
      }
    }
    List<Source> results = sources.list(before, query, limit + 1);
    boolean hasNext = results.size() > limit;
    List<Source> items = hasNext ? results.subList(0, limit) : results;
    String next = hasNext
        ? cursors.encode(new Cursor(Long.parseLong(items.getLast().id()), query))
        : null;
    return new Page(items, next);
  }

  /**
   * 문서 조회 경로에 허용된 식별자만 숫자로 변환함.
   *
   * @param id 선행 0이 없는 양의 정수 문자열
   * @return DB 조회에 사용할 출처 ID
   */
  private static long parseId(String id) {
    try {
      if (!id.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
      return Long.parseLong(id);
    } catch (NumberFormatException invalid) {
      throw error(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
    }
  }

  /**
   * 내부 사유를 노출하지 않는 출처 요청 오류를 구성함.
   *
   * @param status 요청 실패에 대응하는 HTTP 상태
   * @param code 호출자가 오류 원인을 구분하는 서비스 코드
   * @return 지정한 상태와 서비스 코드를 포함한 예외
   */
  private static ApiException error(HttpStatus status, String code) {
    return new ApiException(status, code, "출처 요청을 확인해 주세요.");
  }

}
