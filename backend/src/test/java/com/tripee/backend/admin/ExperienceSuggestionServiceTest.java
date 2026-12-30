package com.tripee.backend.admin;

import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.service.admin.EditLockService;
import com.tripee.backend.service.admin.ExperienceSuggestionProvider;
import com.tripee.backend.service.admin.ExperienceSuggestionService;
import com.tripee.backend.common.exception.ApiException;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 경험 추천 요청과 AI 응답의 유효성, 호출 제한 시간과 초안 보존을 검증함. */
@Tag("service")
class ExperienceSuggestionServiceTest {
  private final DraftRepository drafts = mock(DraftRepository.class);
  private final SourceRepository sources = mock(SourceRepository.class);
  private final EditLockService locks = mock(EditLockService.class);
  private final ExperienceSuggestionProvider provider = mock(ExperienceSuggestionProvider.class);
  private final ExperienceSuggestionService service = new ExperienceSuggestionService(drafts, sources, locks, provider);
  private final MockHttpSession session = new MockHttpSession();
  private final JsonMapper json = new JsonMapper();
  private final AtomicBoolean insideLease = new AtomicBoolean();

  /** 잠금 콜백 실행 여부를 추적하고 기준 초안과 등록된 출처를 준비해 AI 호출 시점을 판별함. */
  @SuppressWarnings("unchecked")
  @BeforeEach void setUp() {
    when(locks.withLease(eq(1L), eq(2L), eq("token"), eq(session), any())).thenAnswer(call -> {
      insideLease.set(true);
      try { return ((Supplier<Object>) call.getArgument(4)).get(); }
      finally { insideLease.set(false); }
    });
    when(drafts.find(1)).thenReturn(Optional.of(json.readTree("{\"revisionId\":\"3\",\"editVersion\":\"0\"}")));
    when(sources.find(4)).thenReturn(Optional.of(new SourceRepository.Source("4", "https://example.org", "출처", null, Instant.EPOCH)));
  }
  /** 이전 테스트의 추천 요청이 다음 테스트까지 실행되지 않도록 전용 실행기를 종료함. */
  @AfterEach void stop() { service.shutdown(); }
  /**
   * 입력 검증과 추천 출처 대조에 공통으로 사용할 유효한 요청을 생성함.
   *
   * @return 초안 ID, 편집 버전과 출처 문서 한 건의 본문을 담은 추천 요청
   */
  private tools.jackson.databind.JsonNode input() {
    return json.readTree("{\"expectedRevisionId\":\"3\",\"expectedEditVersion\":\"0\",\"sources\":[{\"sourceDocumentId\":\"4\",\"text\":\"자료 본문\"}]}");
  }

  /** 편집 잠금 확인을 마친 뒤 AI를 호출하고 추천 결과에 기준 버전과 출처를 포함하되 초안에 저장하지 않는지 확인함. */
  @Test void returnsUnpersistedSuggestionsAndCallsProviderOutsideLease() {
    when(provider.generate(anyList())).thenAnswer(call -> {
      assertThat(insideLease).isFalse();
      return json.readTree("{\"experiences\":[{\"title\":\"경험\",\"body\":\"내용\",\"sourceDocumentIds\":[\"4\"]}],\"warnings\":[]}");
    });
    ExperienceSuggestionService.Response result = service.suggest(1, 2, "token", session, input());
    assertThat(result.basedOnRevisionId()).isEqualTo("3");
    assertThat(result.basedOnEditVersion()).isEqualTo("0");
    assertThat(result.persisted()).isFalse();
    assertThat(result.experiences()).singleElement().satisfies(e -> assertThat(e.sourceDocumentIds()).containsExactly("4"));
    verify(drafts, never()).replace(anyLong(), anyLong(), any(), any());
  }

  /** 초안 버전이 오래됐거나 등록되지 않은 출처를 참조하면 AI 호출 전에 거부하는지 확인함. */
  @Test void rejectsStaleVersionAndUnregisteredSourceBeforeCallingProvider() {
    ObjectNode stale = (ObjectNode) input();
    stale.put("expectedEditVersion", "1");
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, stale)).isInstanceOfSatisfying(ApiException.class,
        e -> assertThat(e.code()).isEqualTo("DRAFT_VERSION_MISMATCH"));
    when(sources.find(4)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, input())).isInstanceOfSatisfying(ApiException.class,
        e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    verifyNoInteractions(provider);
  }

  /** AI가 요청에 없는 출처를 인용하거나 같은 ID를 반복하면 응답을 거부하는지 확인함. */
  @Test void rejectsProviderInventedOrRepeatedSourceIds() {
    when(provider.generate(anyList())).thenReturn(json.readTree("{\"experiences\":[{\"title\":\"경험\",\"body\":\"내용\",\"sourceDocumentIds\":[\"5\"]}],\"warnings\":[]}"),
        json.readTree("{\"experiences\":[{\"title\":\"경험\",\"body\":\"내용\",\"sourceDocumentIds\":[\"4\",\"4\"]}],\"warnings\":[]}"));
    for (int i = 0; i < 2; i++) assertThatThrownBy(() -> service.suggest(1, 2, "token", session, input()))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("AI_INVALID_RESPONSE"));
  }

  /** 원문이 길이 제한을 넘거나 AI 제공자가 예외를 던져도 초안이 교체되지 않는지 확인함. */
  @Test void rejectsInputLengthAndProviderFailureWithoutSaving() {
    ObjectNode oversized = (ObjectNode) input();
    ((tools.jackson.databind.node.ObjectNode) oversized.get("sources").get(0)).put("text", "가".repeat(10001));
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, oversized)).isInstanceOf(ApiException.class);
    when(provider.generate(anyList())).thenThrow(new IllegalStateException("private provider error"));
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, input())).isInstanceOfSatisfying(ApiException.class,
        e -> assertThat(e.code()).isEqualTo("AI_UPSTREAM_ERROR"));
    verify(drafts, never()).replace(anyLong(), anyLong(), any(), any());
  }

  /** 호출 스레드가 인터럽트되면 진행 중인 AI 작업을 취소하고 호출자의 인터럽트 상태를 복원하는지 확인함. */
  @Test
  void interruptionCancelsProviderAndRestoresCallerInterruptFlag() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch cancelled = new CountDownLatch(1);
    when(provider.generate(anyList())).thenAnswer(call -> {
      started.countDown();
      try {
        new CountDownLatch(1).await(10, TimeUnit.SECONDS);
      } catch (InterruptedException interrupted) {
        cancelled.countDown();
      }
      return null;
    });
    FutureTask<Boolean> caller = new FutureTask<>(() -> {
      assertThatThrownBy(() -> service.suggest(1, 2, "token", session, input()))
          .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("AI_UPSTREAM_ERROR"));
      return Thread.currentThread().isInterrupted();
    });
    Thread thread = Thread.startVirtualThread(caller);
    try {
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
      thread.interrupt();
      assertThat(caller.get(5, TimeUnit.SECONDS)).isTrue();
      assertThat(cancelled.await(5, TimeUnit.SECONDS)).isTrue();
      verify(drafts, never()).replace(anyLong(), anyLong(), any(), any());
    } finally {
      thread.interrupt();
    }
  }

  /** AI 응답이 제한 시간을 넘기면 초안을 저장하지 않고 504 시간 초과 오류를 반환하는지 확인함. */
  @Test void abortsSlowProviderWithoutSavingDraft() {
    var shortTimeout = new ExperienceSuggestionService(drafts, sources, locks, provider, java.time.Duration.ofMillis(50));
    try {
      when(provider.generate(anyList())).thenAnswer(call -> { Thread.sleep(10_000); return null; });
      assertThatThrownBy(() -> shortTimeout.suggest(1, 2, "token", session, input()))
          .isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status().value()).isEqualTo(504);
            assertThat(e.code()).isEqualTo("AI_TIMEOUT");
          });
      verify(drafts, never()).replace(anyLong(), anyLong(), any(), any());
    } finally { shortTimeout.shutdown(); }
  }

  /** 잘못된 리비전 ID와 편집 버전, 빈 출처 목록과 공백 원문은 AI에 전달하지 않는지 확인함. */
  @Test void rejectsMalformedAndOutOfRangeRequests() {
    ObjectNode bad = (ObjectNode) input();
    bad.put("expectedRevisionId", "0");
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, bad)).isInstanceOf(ApiException.class);
    bad.put("expectedRevisionId", "9223372036854775808");
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, bad)).isInstanceOf(ApiException.class);
    bad.put("expectedRevisionId", "3").put("expectedEditVersion", "-1");
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, bad)).isInstanceOf(ApiException.class);
    bad.put("expectedEditVersion", "0").putArray("sources");
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, bad)).isInstanceOf(ApiException.class);
    ObjectNode blank = (ObjectNode) input();
    ((tools.jackson.databind.node.ObjectNode) blank.get("sources").get(0)).put("text", " ");
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, blank)).isInstanceOf(ApiException.class);
    verifyNoInteractions(provider);
  }

  /** 필수 항목이 빠졌거나 제목이 공백이거나 경고에 숫자가 들어간 AI 응답을 거부하는지 확인함. */
  @Test void rejectsInvalidProviderShapeAndBlankContent() {
    when(provider.generate(anyList())).thenReturn(json.readTree("{}"),
        json.readTree("{\"experiences\":[{\"title\":\" \",\"body\":\"본문\",\"sourceDocumentIds\":[\"4\"]}],\"warnings\":[]}"),
        json.readTree("{\"experiences\":[],\"warnings\":[1]}"));
    for (int i = 0; i < 3; i++) assertThatThrownBy(() -> service.suggest(1, 2, "token", session, input()))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("AI_INVALID_RESPONSE"));
  }

  /** 출처 원문을 합쳐 3만 자까지 허용하고 한 글자라도 초과하면 AI 호출 전에 413으로 거부되는지 확인함. */
  @Test void acceptsThirtyThousandCharactersAndRejectsOneMoreBeforeCallingProvider() {
    ObjectNode input = (ObjectNode) input();
    ArrayNode entries = input.putArray("sources");
    for (int i = 0; i < 3; i++) entries.addObject().put("sourceDocumentId", "4").put("text", "가".repeat(10_000));
    when(provider.generate(anyList())).thenReturn(json.readTree("{\"experiences\":[],\"warnings\":[]}"));
    assertThat(service.suggest(1, 2, "token", session, input).experiences()).isEmpty();
    entries.addObject().put("sourceDocumentId", "4").put("text", "가");
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, input))
        .isInstanceOfSatisfying(ApiException.class, e -> {
          assertThat(e.status().value()).isEqualTo(413);
          assertThat(e.code()).isEqualTo("PAYLOAD_TOO_LARGE");
        });
    verify(provider, times(1)).generate(anyList());
  }

  /** 본문 3천 자와 검토 경고는 허용하지만 본문이 더 길거나 후보가 6개인 응답은 거부하는지 확인함. */
  @Test void enforcesCandidateCountAndOutputLength() {
    ObjectNode output = json.createObjectNode();
    ArrayNode experiences = output.putArray("experiences");
    output.putArray("warnings").add("확인 필요");
    ObjectNode item = experiences.addObject().put("title", "가".repeat(200)).put("body", "나".repeat(3000));
    item.putArray("sourceDocumentIds").add("4");
    when(provider.generate(anyList())).thenReturn(output);
    assertThat(service.suggest(1, 2, "token", session, input()).warnings()).containsExactly("확인 필요");
    item.put("body", "나".repeat(3001));
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, input()))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("AI_INVALID_RESPONSE"));
    item.put("body", "본문");
    for (int i = 0; i < 5; i++) experiences.add(item.deepCopy());
    assertThatThrownBy(() -> service.suggest(1, 2, "token", session, input()))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("AI_INVALID_RESPONSE"));
  }
}
