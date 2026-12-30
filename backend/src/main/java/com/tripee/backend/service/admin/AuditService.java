package com.tripee.backend.service.admin;

import com.tripee.backend.repository.admin.AuditRepository;
import com.tripee.backend.common.exception.ApiException;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 관리자 감사 이력과 특정 도시의 과거 게시 버전에 대한 조회 조건을 검증함. */
@Service
@Profile("postgres")
public class AuditService {
  private final AuditRepository audit;
  private final CursorCodec cursors;

  /**
   * 관리자 변경 기록 조회와 목록 커서 처리를 구성함.
   *
   * @param audit 감사 이벤트와 과거 게시 기록 조회 저장소
   * @param json 커서를 변환할 매퍼
   */
  public AuditService(AuditRepository audit, ObjectMapper json) {
    this.audit = audit;
    this.cursors = new CursorCodec(json);
  }

  /**
   * 감사 이력 ID를 확인하고 해당 기록이 없으면 404 오류를 반환함.
   *
   * @param id 감사 이벤트의 문자열 ID
   * @return 작업자와 변경 전후 기록을 포함한 감사 상세
   * @throws ApiException ID가 잘못되었거나 해당 이벤트가 없는 경우
   */
  public JsonNode find(String id) {
    return audit.find(parseId(id)).orElseThrow(() ->
        new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "이력을 찾을 수 없어요."));
  }

  /**
   * 도시 ID와 게시 버전 ID가 함께 일치하는 과거 게시 내용을 찾음.
   *
   * @param cityId 처리 대상 도시 ID
   * @param revisionId 해당 도시의 일반 게시본 ID
   * @return 게시 당시 안전정보를 포함한 게시 기록
   * @throws ApiException 식별자가 잘못되었거나 해당 게시본을 찾을 수 없는 경우
   */
  public JsonNode historicalPublication(String cityId, String revisionId) {
    return audit.historicalPublication(parseId(cityId), parseId(revisionId)).orElseThrow(() ->
        new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "게시 이력을 찾을 수 없어요."));
  }

  /**
   * 도시 필터가 달라진 커서를 거부하고 한 건을 더 조회해 다음 페이지 유무를 판단함.
   *
   * @param cityRefId 삭제 후에도 사용하는 도시 참조 ID, 전체 조회 시 {@code null}
   * @param cursor 이전 응답의 다음 페이지 커서, 최초 조회 시 {@code null}
   * @param limit 페이지당 결과 수로 1~100까지 허용함
   * @return 감사 요약 목록과 다음 페이지 커서
   * @throws ApiException 도시 필터나 페이지 크기 또는 커서가 잘못된 경우
   */
  public Page list(String cityRefId, String cursor, int limit) {
    if (limit < 1 || limit > 100) throw invalid();
    Long city = cityRefId == null ? null : parseId(cityRefId);
    Long before = null;
    if (cursor != null) {
      try {
        Cursor decoded = cursors.decode(cursor, Cursor.class);
        if (!java.util.Objects.equals(decoded.cityRefId(), city) || decoded.before() <= 0) throw new IllegalArgumentException();
        before = decoded.before();
      } catch (RuntimeException invalid) {
        throw invalid();
      }
    }
    List<JsonNode> results = audit.list(city, before, limit + 1);
    boolean hasNext = results.size() > limit;
    List<JsonNode> items = hasNext ? results.subList(0, limit) : results;
    // 한 건 더 읽은 항목을 다음 페이지에서 누락하지 않도록 실제 응답의 마지막 ID를 저장함.
    String next = hasNext
        ? cursors.encode(new Cursor(Long.parseLong(items.getLast().get("id").asString()), city))
        : null;
    return new Page(items, next);
  }

  /**
   * 감사 조회에 쓰는 ID를 선행 0 없는 양의 정수로 제한함.
   *
   * @param id 경로 또는 조회 조건에서 전달된 식별자
   * @return 검증한 숫자 ID
   * @throws ApiException 양의 정수 표기 또는 범위를 벗어난 경우
   */
  private static long parseId(String id) {
    try {
      if (!id.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
      return Long.parseLong(id);
    } catch (NumberFormatException invalid) {
      throw invalid();
    }
  }

  /**
   * 잘못된 필터와 커서를 같은 조회 오류로 변환함.
   *
   * @return 400 조회 조건 오류
   */
  private static ApiException invalid() {
    return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "이력 조회 조건을 확인해 주세요.");
  }

  /**
   * 목록을 이어 볼 때 도시 필터가 섞이지 않도록 조회 기준을 저장함.
   *
   * @param before 직전 페이지 마지막 항목의 ID로 다음 조회에서는 이 값을 제외함
   * @param cityRefId 조회 대상 도시 ID, 전체 조회이면 {@code null}
   */
  public record Cursor(long before, Long cityRefId) {}
  /**
   * 감사 상세를 열기 전에 표시할 이벤트 요약을 묶음.
   *
   * @param items 해당 페이지의 감사 요약, 일치하는 기록이 없으면 빈 목록
   * @param nextCursor 같은 조회 조건에서 사용할 다음 커서, 마지막 페이지이면 {@code null}
   */
  public record Page(List<JsonNode> items, String nextCursor) {}
}
