package com.tripee.backend.admin;

import com.tripee.backend.repository.admin.AuditRepository;
import com.tripee.backend.service.admin.AuditService;
import com.tripee.backend.common.exception.ApiException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 감사 이력 식별자와 도시별 커서 유효성, 이력이 없을 때의 오류 처리를 검증함. */
@Tag("service")
class AuditServiceTest {
  private final AuditRepository repository = mock(AuditRepository.class);
  private final JsonMapper json = new JsonMapper();
  private final AuditService service = new AuditService(repository, json);

  /**
   * 감사 이벤트나 게시 리비전 ID의 형식 또는 범위가 잘못되면 저장소 조회를 생략하는지 확인함.
   *
   * @param id 조회 전에 거부해야 하는 형식 또는 범위의 식별자
   */
  @ParameterizedTest
  @ValueSource(strings = {"0", "01", "-1", "9223372036854775808"})
  void rejectsInvalidIdsWithoutQueryingDatabase(String id) {
    assertThatThrownBy(() -> service.find(id)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> service.historicalPublication("1", id)).isInstanceOf(ApiException.class);
    verifyNoInteractions(repository);
  }

  /** 저장소가 감사 이벤트나 과거 게시본을 찾지 못하면 같은 리소스 누락 오류를 반환하는지 확인함. */
  @Test
  void reportsMissingEventAndHistoricalPublication() {
    when(repository.find(4)).thenReturn(Optional.empty());
    when(repository.historicalPublication(1, 4)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.find("4")).isInstanceOfSatisfying(ApiException.class,
        e -> assertThat(e.code()).isEqualTo("RESOURCE_NOT_FOUND"));
    assertThatThrownBy(() -> service.historicalPublication("1", "4")).isInstanceOfSatisfying(ApiException.class,
        e -> assertThat(e.code()).isEqualTo("RESOURCE_NOT_FOUND"));
  }

  /** 기존 커서 형식으로 이력을 중복 없이 이어서 조회하고 다른 도시에서의 재사용은 거부하는지 확인함. */
  @Test
  void paginatesWithoutRepeatingItemsAndBindsCursorToCity() {
    JsonNode newest = json.readTree("{\"id\":\"3\"}");
    JsonNode older = json.readTree("{\"id\":\"2\"}");
    when(repository.list(1L, null, 2)).thenReturn(List.of(newest, older));
    when(repository.list(1L, 3L, 2)).thenReturn(List.of(older));
    AuditService.Page first = service.list("1", null, 1);
    assertThat(first.items()).containsExactly(newest);
    // 이전에 발급한 커서와 호환되어야 함. {"before":3,"cityRefId":1}
    assertThat(first.nextCursor()).isEqualTo("eyJiZWZvcmUiOjMsImNpdHlSZWZJZCI6MX0");
    AuditService.Page second = service.list("1", first.nextCursor(), 1);
    assertThat(second.items()).containsExactly(older);
    assertThat(second.nextCursor()).isNull();
    assertThatThrownBy(() -> service.list("2", first.nextCursor(), 1)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> service.list("1", "not-a-valid-cursor", 1)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> service.list("1", null, 0)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> service.list("1", null, 101)).isInstanceOf(ApiException.class);
    verify(repository).list(1L, null, 2);
    verify(repository).list(1L, 3L, 2);
    verifyNoMoreInteractions(repository);
  }
}
