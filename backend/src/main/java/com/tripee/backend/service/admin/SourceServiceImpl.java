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
  private static final Set<String> PUBLISHERS =
      Set.of("GOVERNMENT", "TOURISM", "OPERATOR", "MEDIA", "INDIVIDUAL", "OTHER", "UNKNOWN");
  private static final Set<String> CHANNELS = Set.of("WEBSITE", "SNS", "OTHER", "UNKNOWN");
  private static final Set<String> FIELDS =
      Set.of("url", "title", "publisher", "publisherType", "channel", "sourcePublishedAt");
  private final SourceRepository sources;
  private final CursorCodec cursors;

  public SourceServiceImpl(SourceRepository sources, ObjectMapper json) {
    this.sources = sources;
    this.cursors = new CursorCodec(json);
  }

  /** 입력 형식과 발행 시각을 검사하고 기관 자료에는 발행처 이름을 요구함. */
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
    if (publisher == null && Set.of("GOVERNMENT", "TOURISM", "OPERATOR").contains(publisherType))
      violations.add(new Violation("/publisher", "INVALID_VALUE", "기관의 발행처를 입력해 주세요."));
    if (!violations.isEmpty())
      throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "출처 요청을 확인해 주세요.", violations);
    return sources.create(url, title, publisher, publisherType, channel, sourcePublishedAt);
  }

  /** 분류가 생략되면 미분류로 처리하고 명시한 값은 허용 목록과 대조함. */
  private static String classification(JsonNode input, String field, Set<String> allowed) {
    if (!input.has(field)) return "UNKNOWN";
    JsonNode value = input.get(field);
    if (!value.isString()) throw error(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
    if (!allowed.contains(value.asString())) throw error(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED");
    return value.asString();
  }

  /** 출처 ID 형식을 검사한 뒤 해당 문서가 없으면 404로 처리함. */
  public Source find(String id) {
    return sources.find(parseId(id)).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND"));
  }

  /** 공백을 정리한 검색어가 커서와 같은지 확인하고 다음 결과가 있을 때만 커서를 발급함. */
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

  private static long parseId(String id) {
    try {
      if (!id.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
      return Long.parseLong(id);
    } catch (NumberFormatException invalid) {
      throw error(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
    }
  }

  private static ApiException error(HttpStatus status, String code) {
    return new ApiException(status, code, "출처 요청을 확인해 주세요.");
  }

}
