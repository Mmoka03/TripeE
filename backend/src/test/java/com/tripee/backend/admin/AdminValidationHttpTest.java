package com.tripee.backend.admin;

import com.tripee.backend.repository.admin.*;
import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.service.admin.*;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static com.tripee.backend.admin.AdminMockFixtures.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 실제 업무 검증을 사용하고 저장소만 목으로 대체해 오류가 HTTP까지 보존되는지 확인함. */
class AdminValidationHttpTest extends AdminHttpTestBase {
  final DraftRepository repository = mock(DraftRepository.class);
  final SafetyRepository safetyRepository = mock(SafetyRepository.class);
  DraftService delegate;

  /** 잠금 검사를 통과한 요청을 실제 초안 서비스와 검증기에 위임해 필드 오류가 응답으로 전달되도록 준비함. */
  @SuppressWarnings("unchecked")
  @BeforeEach
  void useRealValidation() {
    when(locks.withLease(anyLong(), anyLong(), anyString(), any(), any()))
        .thenAnswer(call -> ((Supplier<Object>) call.getArgument(4)).get());
    when(repository.find(CITY_ID)).thenReturn(Optional.of(fixture("draft")));
    when(safetyRepository.current(CITY_ID)).thenReturn(Optional.of(fixture("safety")));
    delegate = new DraftService(repository, locks, new DraftWriteValidator(), safetyRepository,
        new PublicationValidator(), new JsonMapper(), mock(AdminCityRepository.class));
    when(drafts.replace(anyLong(), anyLong(), anyString(), anyString(), any(), any()))
        .thenAnswer(c -> delegate.replace(c.getArgument(0), c.getArgument(1), c.getArgument(2),
            c.getArgument(3), c.getArgument(4), c.getArgument(5)));
    when(drafts.publish(anyLong(), anyLong(), anyString(), any(), any()))
        .thenAnswer(c -> delegate.publish(c.getArgument(0), c.getArgument(1), c.getArgument(2),
            c.getArgument(3), c.getArgument(4)));
    when(drafts.reviewSafety(anyLong(), anyLong(), anyString(), any(), any()))
        .thenAnswer(c -> delegate.reviewSafety(c.getArgument(0), c.getArgument(1), c.getArgument(2),
            c.getArgument(3), c.getArgument(4)));
  }

  /** 출처 근거 메모가 4천 자를 넘으면 해당 항목의 정확한 경로를 알려주고 초안을 저장하지 않는지 확인함. */
  @Test
  void nestedSourceFailureIncludesPointerWithoutWriting() throws Exception {
    JsonNode input = fixture("write");
    ((ObjectNode) input.get("contentItems").get(0).get("sources").get(0)).put("evidenceNote", "가".repeat(4001));
    mvc.perform(lease(put(CITY_PATH + "/draft")).header("If-Match", "\"draft-101-" + VERSION + "\"")
            .contentType("application/json").content(input.toString()))
        .andExpect(problem(422, "VALIDATION_FAILED", CITY_PATH + "/draft"))
        .andExpect(jsonPath("$.violations[0].path").value("/contentItems/0/sources/0/evidenceNote"))
        .andExpect(jsonPath("$.violations[0].code").isNotEmpty())
        .andExpect(jsonPath("$.violations[0].message").isNotEmpty());
    verify(repository, never()).replace(anyLong(), anyLong(), any(), any());
  }

  /** 사진 대체 문구가 빠지면 필수 필드 경로를 응답하고 게시를 실행하지 않는지 확인함. */
  @Test
  void publicationReturnsSameViolationsAsPreviewWithoutPublishing() throws Exception {
    JsonNode draft = fixture("draft");
    ((ObjectNode) draft.get("photos").get(0)).putNull("altText");
    when(repository.find(CITY_ID)).thenReturn(Optional.of(draft));
    mvc.perform(lease(post(CITY_PATH + "/draft/publications")).contentType("application/json")
            .content("{\"expectedRevisionId\":\"101\",\"expectedEditVersion\":\"" + VERSION + "\"}"))
        .andExpect(problem(422, "PUBLICATION_NOT_READY", CITY_PATH + "/draft/publications"))
        .andExpect(jsonPath("$.violations[0].path").value("/photos/0/altText"))
        .andExpect(jsonPath("$.violations[0].code").value("REQUIRED"));
    verify(repository, never()).publish(anyLong(), anyLong(), any(), any());
  }

  /** 안전정보 재검토 요청의 잘못된 검토 상태를 본문 내 안전정보 경로로 표시하고 저장하지 않는지 확인함. */
  @Test
  void safetyReviewUsesItsRequestBodyPrefix() throws Exception {
    ObjectNode input = new JsonMapper().createObjectNode().put("expectedRevisionId", "101")
        .put("expectedEditVersion", VERSION);
    input.set("reviewedPublicSafetyRevisionId", fixture("safety").get("revisionId"));
    input.set("safety", new JsonMapper().readTree("{\"reviewState\":\"INVALID\",\"items\":[]}"));
    mvc.perform(lease(post(CITY_PATH + "/draft/safety-reviews")).contentType("application/json").content(input.toString()))
        .andExpect(problem(422, "VALIDATION_FAILED", CITY_PATH + "/draft/safety-reviews"))
        .andExpect(jsonPath("$.violations[0].path").value("/safety/reviewState"));
    verify(repository, never()).reviewSafety(anyLong(), anyLong(), any(), any(), any());
  }

  /** 출처 URL과 제목, 발행처가 모두 잘못되면 세 필드의 오류를 한 번에 반환하고 저장소 접근을 막는지 확인함. */
  @Test
  void sourceErrorsIdentifyEachInvalidField() throws Exception {
    SourceRepository sourceRepository = mock(SourceRepository.class);
    var service = new SourceServiceImpl(sourceRepository, new JsonMapper());
    when(sources.create(any())).thenAnswer(c -> service.create(c.getArgument(0)));
    mvc.perform(auth(post(ROOT + "/source-documents")).contentType("application/json")
            .content("{\"url\":\"javascript:invalid\",\"title\":\" \",\"publisher\":\" \"}"))
        .andExpect(problem(422, "VALIDATION_FAILED", ROOT + "/source-documents"))
        .andExpect(jsonPath("$.violations[*].path").value(org.hamcrest.Matchers.contains("/url", "/title", "/publisher")));
    verifyNoInteractions(sourceRepository);
  }

  /** JSON 구문 오류에는 필드별 위반 목록을 만들지 않고 400으로 응답하는지 확인함. */
  @Test
  void malformedJsonKeeps400WithoutInventingFieldErrors() throws Exception {
    mvc.perform(lease(put(CITY_PATH + "/draft")).contentType("application/json").content("{"))
        .andExpect(problem(400, "MALFORMED_REQUEST", CITY_PATH + "/draft"))
        .andExpect(jsonPath("$.violations").doesNotExist());
  }
}
