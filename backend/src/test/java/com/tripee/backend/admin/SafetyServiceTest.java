package com.tripee.backend.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.EditLockRepository;
import com.tripee.backend.repository.admin.SafetyRepository;
import com.tripee.backend.service.admin.AdminSession;
import com.tripee.backend.service.admin.DraftWriteValidator;
import com.tripee.backend.service.admin.PublicationValidator;
import com.tripee.backend.service.admin.SafetyService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 도시 잠금 대기 중 세션 만료와 독립 게시 요청의 버전 전제조건을 검증함. */
@Tag("service")
class SafetyServiceTest {
  private final SafetyRepository safety = mock(SafetyRepository.class);
  private final DraftRepository drafts = mock(DraftRepository.class);
  private final EditLockRepository locks = mock(EditLockRepository.class);
  private final TransactionTemplate transactions = mock(TransactionTemplate.class);
  private final JsonMapper json = new JsonMapper();
  private final Instant now = Instant.parse("2026-01-01T00:00:00Z");
  private final SafetyService service = new SafetyService(safety, drafts, locks, new DraftWriteValidator(),
      new PublicationValidator(), transactions, Clock.fixed(now, ZoneOffset.UTC));

  /** 도시 행을 잠그는 동안 세션이 무효화되면 안전정보 조회와 저장을 모두 중단하는지 확인함. */
  @SuppressWarnings("unchecked")
  @Test
  void sessionInvalidatedWhileWaitingForCityLockCannotPublishSafety() {
    when(transactions.execute(any())).thenAnswer(call ->
        ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(null));
    var session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("1", "A", now));
    doAnswer(call -> { session.invalidate(); return null; }).when(locks).lockCity(1);
    assertThatThrownBy(() -> service.publish(1, 1, "\"safety-1-empty\"",
        json.readTree("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}"), session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("SESSION_EXPIRED"));
    verifyNoInteractions(safety, drafts);
  }

  /** 세션 만료, 버전 누락·형식 오류·불일치, 빈 입력을 구별하고 예외 발생 시 쓰기 작업이 없는지 확인함. */
  @SuppressWarnings("unchecked")
  @Test
  void rejectsExpiredSessionsAndInvalidVersionPreconditionsBeforeWriting() {
    when(transactions.execute(any())).thenAnswer(call -> ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(null));
    when(safety.current(1)).thenReturn(Optional.of(json.readTree("{\"revisionId\":null,\"reviewState\":\"UNVERIFIED\",\"items\":[]}")));
    JsonNode input = json.readTree("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}");
    var session = new MockHttpSession();
    assertThatThrownBy(() -> service.publish(1, 1, null, input, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("SESSION_EXPIRED"));
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("1", "A", now));
    assertThatThrownBy(() -> service.publish(1, 1, null, input, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PRECONDITION_REQUIRED"));
    assertThatThrownBy(() -> service.publish(1, 1, "bad", input, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MALFORMED_REQUEST"));
    assertThatThrownBy(() -> service.publish(1, 1, "\"safety-1-old\"", input, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("SAFETY_VERSION_MISMATCH"));
    assertThatThrownBy(() -> service.publish(1, 1, "\"safety-1-empty\"", null, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    verifyNoInteractions(drafts);
  }
}
