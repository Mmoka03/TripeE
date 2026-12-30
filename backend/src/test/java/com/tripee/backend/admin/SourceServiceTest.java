package com.tripee.backend.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.service.admin.SourceService;
import com.tripee.backend.service.admin.SourceServiceImpl;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 출처 등록에 필요한 문서 정보의 검증과 검색 조건을 유지하는 커서 처리를 확인함. */
@Tag("service")
class SourceServiceTest {
  private final SourceRepository repository = mock(SourceRepository.class);
  private final JsonMapper json = new JsonMapper();
  private final SourceService service = new SourceServiceImpl(repository, json);

  /**
   * 잘못된 숫자 형식이나 범위를 벗어난 문서 ID는 저장소 조회 전에 거절하는지 확인함.
   *
   * @param id 숫자 표기가 잘못됐거나 양의 long 범위를 벗어난 출처 ID
   */
  @ParameterizedTest
  @ValueSource(strings = {"0", "01", "-1", "9223372036854775808"})
  void rejectsMalformedAndOverflowingIds(String id) {
    assertThatThrownBy(() -> service.find(id)).isInstanceOf(ApiException.class);
    verifyNoInteractions(repository);
  }

  /** 스킴이 빠진 URL과 공백으로 된 제목·발행처의 오류 경로를 한 번에 반환하는지 확인함. */
  @Test
  void reportsSchemeRelativeUrlAlongsideInvalidTitleAndPublisher() {
    ObjectNode input = json.createObjectNode().put("url", "//example.org/a").put("title", " ").put("publisher", " ");
    assertThatThrownBy(() -> service.create(input)).isInstanceOfSatisfying(ApiException.class, error -> {
      assertThat(error.code()).isEqualTo("VALIDATION_FAILED");
      assertThat(error.violations()).extracting(v -> v.path()).containsExactly("/url", "/title", "/publisher");
    });
    verifyNoInteractions(repository);
  }

  /** 파일 URL과 1~100 범위를 벗어난 페이지 크기를 저장소 호출 전에 거절하는지 확인함. */
  @Test
  void rejectsNonHttpUrlsAndInvalidPagination() {
    ObjectNode input = json.createObjectNode().put("url", "file:///tmp/data")
        .put("title", "source").putNull("publisher");
    assertThatThrownBy(() -> service.create(input)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> service.list(null, 0, null)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> service.list(null, 101, null)).isInstanceOf(ApiException.class);
    verifyNoInteractions(repository);
  }

  /** 제목 500자와 발행처 200자는 허용하고 길이 초과, 공백, URL 누락은 등록 전에 거절하는지 확인함. */
  @Test
  void validatesCreationFieldsAndLengthBoundaries() {
    ObjectNode input = json.createObjectNode().put("url", "https://example.org").put("title", "가".repeat(500))
        .put("publisher", "가".repeat(200));
    var source = new SourceRepository.Source("1", "https://example.org", "title", null, Instant.EPOCH);
    when(repository.create(anyString(), anyString(), anyString(), eq("UNKNOWN"), eq("UNKNOWN"), isNull())).thenReturn(source);
    assertThat(service.create(input)).isEqualTo(source);
    input.put("title", "가".repeat(501));
    assertThatThrownBy(() -> service.create(input)).isInstanceOf(ApiException.class);
    input.put("title", " ");
    assertThatThrownBy(() -> service.create(input)).isInstanceOf(ApiException.class);
    input.put("title", "제목").put("publisher", "가".repeat(201));
    assertThatThrownBy(() -> service.create(input)).isInstanceOf(ApiException.class);
    input.put("publisher", " ");
    assertThatThrownBy(() -> service.create(input)).isInstanceOf(ApiException.class);
    input.putNull("publisher").remove("url");
    assertThatThrownBy(() -> service.create(input)).isInstanceOf(ApiException.class);
    verify(repository, times(1)).create(anyString(), anyString(), anyString(), eq("UNKNOWN"), eq("UNKNOWN"), isNull());
  }

  /** 검색어 공백을 정리한 기존 형식의 커서로 이어 읽을 수 있고 다른 검색어에는 재사용할 수 없는지 확인함. */
  @Test
  void sourcePaginationPreservesSearchAndRejectsInvalidCursor() {
    var a = new SourceRepository.Source("3", "https://example.org/a", "자료", null, Instant.EPOCH);
    var b = new SourceRepository.Source("2", "https://example.org/b", "자료", null, Instant.EPOCH);
    when(repository.list(null, "자료", 2)).thenReturn(List.of(a, b));
    when(repository.list(3L, "자료", 2)).thenReturn(List.of(b));
    SourceService.Page first = service.list(null, 1, " 자료 ");
    assertThat(first.items()).containsExactly(a);
    // 이전에 발급한 커서와 호환되어야 함. {"before":3,"query":"자료"}
    assertThat(first.nextCursor()).isEqualTo("eyJiZWZvcmUiOjMsInF1ZXJ5Ijoi7J6Q66OMIn0");
    SourceService.Page last = service.list(first.nextCursor(), 1, "자료");
    assertThat(last.items()).containsExactly(b);
    assertThat(last.nextCursor()).isNull();
    assertThatThrownBy(() -> service.list(first.nextCursor(), 1, "다른 검색" )).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> service.list("invalid", 1, "자료")).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> service.list(null, 1, "가".repeat(101))).isInstanceOf(ApiException.class);
    when(repository.find(1)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.find("1")).isInstanceOfSatisfying(ApiException.class,
        e -> assertThat(e.code()).isEqualTo("RESOURCE_NOT_FOUND"));
  }

  /**
   * 요청 구조, 필수 필드 또는 값의 타입이 잘못되면 문서 저장 전에 형식 오류를 반환하는지 확인함.
   *
   * @param request 구조, 필수 필드 또는 값의 타입이 잘못된 출처 등록 JSON 문자열
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "null", "[]", "{}", "{\"url\":\"https://example.org\",\"title\":\"자료\"}",
      "{\"url\":null,\"title\":\"자료\",\"publisher\":null}",
      "{\"url\":\"https://example.org\",\"title\":null,\"publisher\":null}",
      "{\"url\":\"https://example.org\",\"title\":\"자료\",\"publisher\":42}",
      "{\"url\":\"https://example.org\",\"title\":\"자료\",\"extra\":null}"
  })
  void rejectsMalformedRequestShapesBeforeDatabaseAccess(String request) {
    assertThatThrownBy(() -> service.create(json.readTree(request))).isInstanceOfSatisfying(ApiException.class,
        error -> assertThat(error.code()).isEqualTo("MALFORMED_REQUEST"));
    verifyNoInteractions(repository);
  }

  /** 발행처가 null인 문서는 등록할 수 있지만 호스트가 없거나 지나치게 긴 URL은 거절되는지 확인함. */
  @Test
  void acceptsNullPublisherAndRejectsUrlWithoutHostAndOversizedUrl() {
    ObjectNode input = json.createObjectNode().put("url", "https://example.org").put("title", "자료").putNull("publisher");
    var expected = new SourceRepository.Source("1", "https://example.org", "자료", null, Instant.EPOCH);
    when(repository.create("https://example.org", "자료", null, "UNKNOWN", "UNKNOWN", null)).thenReturn(expected);
    assertThat(service.create(input)).isEqualTo(expected);
    input.put("url", "https:/missing-host");
    assertThatThrownBy(() -> service.create(input)).isInstanceOfSatisfying(ApiException.class,
        error -> assertThat(error.code()).isEqualTo("VALIDATION_FAILED"));
    input.put("url", "https://example.org/" + "a".repeat(4096));
    assertThatThrownBy(() -> service.create(input)).isInstanceOfSatisfying(ApiException.class,
        error -> assertThat(error.code()).isEqualTo("VALIDATION_FAILED"));
    verify(repository, times(1)).create(anyString(), anyString(), isNull(), eq("UNKNOWN"), eq("UNKNOWN"), isNull());
  }

  /** 발행 주체와 게시 채널을 별도로 저장하며 시차가 명시된 원문 게시 시각을 UTC로 환산하는지 검증함. */
  @Test
  void recordsOfficialPublisherAndChannelSeparatelyAndHonoursExplicitSourceTime() {
    ObjectNode input = json.createObjectNode().put("url", "https://example.org/notice").put("title", "운영 공지")
        .put("publisher", "운영 기관").put("publisherType", "OPERATOR").put("channel", "SNS")
        .put("sourcePublishedAt", "2026-06-01T09:00:00+09:00");
    service.create(input);
    verify(repository).create("https://example.org/notice", "운영 공지", "운영 기관",
        "OPERATOR", "SNS", Instant.parse("2026-06-01T00:00:00Z"));
    input.put("sourcePublishedAt", "2026-06-01");
    assertThatThrownBy(() -> service.create(input)).isInstanceOf(ApiException.class);
    input.putNull("sourcePublishedAt").putNull("publisher");
    assertThatThrownBy(() -> service.create(input)).isInstanceOf(ApiException.class);
    input.put("publisherType", "OFFICIAL_BY_URL");
    assertThatThrownBy(() -> service.create(input)).isInstanceOf(ApiException.class);
    verifyNoMoreInteractions(repository);
  }
}
