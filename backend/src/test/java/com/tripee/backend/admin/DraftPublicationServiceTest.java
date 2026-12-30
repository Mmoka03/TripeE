package com.tripee.backend.admin;

import com.tripee.backend.common.exception.Violation;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.*;
import com.tripee.backend.service.admin.*;
import com.tripee.backend.service.admin.DraftService;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.ArrayNode;
import static com.tripee.backend.admin.AdminMockFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 초안 전체 교체와 게시 과정에서 버전 조건, 게시 가능 여부와 안전정보 충돌 처리를 검증함. */
@Tag("service")
class DraftPublicationServiceTest {
  final DraftRepository repository=mock(DraftRepository.class);
  final EditLockService locks=mock(EditLockService.class);
  final SafetyRepository safety=mock(SafetyRepository.class);
  final AdminCityRepository cities=mock(AdminCityRepository.class);
  final DraftService service=new DraftService(repository,locks,new DraftWriteValidator(),safety,new PublicationValidator(),new JsonMapper(),cities);
  final MockHttpSession session=new MockHttpSession();
  final JsonNode before=fixture("draft"), publicSafety=fixture("safety");
  static final String TOKEN="test-lease";
  static final String ETAG="\"draft-101-"+VERSION+"\"";
  /**
   * 미리보기와 게시 요청에서 비교할 초안 버전을 고정함.
   *
   * @return 기대 리비전 ID와 편집 버전을 담은 요청 본문
   */
  JsonNode expected(){return body("{\"expectedRevisionId\":\"101\",\"expectedEditVersion\":\""+VERSION+"\"}");}

  /** 편집권 검사를 통과한 요청이 현재 초안을 조회하도록 세션과 저장소 동작을 준비함. */
  @SuppressWarnings("unchecked")
  @BeforeEach void prepare() {
    session.setAttribute(AdminSession.ATTRIBUTE,new AdminSession("3","테스트 관리자",NOW));
    when(locks.withLease(eq(CITY_ID),eq(ACTOR),eq(TOKEN),same(session),any())).thenAnswer(call->((Supplier<Object>)call.getArgument(4)).get());
    when(repository.find(CITY_ID)).thenReturn(Optional.of(before));
  }
  /** 초안 전체를 저장한 뒤 저장소에서 다시 읽은 편집 버전으로 ETag를 구성하는지 확인함. */
  @Test void validWholeReplacementReturnsNewDatabaseVersion() {
    JsonNode input = fixture("write");
    ObjectNode after = (ObjectNode) fixture("draft");
    after.put("editVersion","9007199254740994");
    when(repository.find(CITY_ID)).thenReturn(Optional.of(before),Optional.of(after));
    Versioned<JsonNode> result = service.replace(CITY_ID,ACTOR,TOKEN,ETAG,input,session);
    assertThat(result.value()).isEqualTo(after);assertThat(result.version()).isEqualTo("\"draft-101-9007199254740994\"");
    verify(repository).replace(CITY_ID,ACTOR,before,input);
  }
  /**
   * If-Match 누락, 약한 ETag, 이전 버전을 구별해 오류를 반환하고 초안 교체를 실행하지 않는지 확인함.
   *
   * @param kind 누락, 약한 ETag 또는 이전 버전 중 요청에 적용할 조건
   * @param code 해당 조건에서 기대하는 서비스 오류 코드
   */
  @ParameterizedTest @CsvSource({"NULL,PRECONDITION_REQUIRED","weak,MALFORMED_REQUEST","stale,RESOURCE_VERSION_MISMATCH"})
  void invalidValidatorsStopReplaceBeforeWriting(String kind,String code) {
    String validator=kind.equals("NULL") ? null : kind.equals("weak") ? "W/"+ETAG : "\"draft-stale\"";
    assertThatThrownBy(()->service.replace(CITY_ID,ACTOR,TOKEN,validator,fixture("write"),session))
        .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo(code));
    verify(repository,never()).replace(anyLong(),anyLong(),any(),any());
  }
  /** 같은 태그 ID가 두 번 포함된 초안은 저장소에 반영하기 전에 거부하는지 확인함. */
  @Test void malformedWholeDraftCannotReachWriteRepository() {
    JsonNode input = fixture("write");
    ((ArrayNode)input.get("tagIds")).add("2");
    assertThatThrownBy(()->service.replace(CITY_ID,ACTOR,TOKEN,ETAG,input,session))
        .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    verify(repository,never()).replace(anyLong(),anyLong(),any(),any());
  }
  /** 미리보기는 게시를 실행하지 않고 실제 게시에는 검증한 초안과 공개 안전정보를 사용하는지 확인함. */
  @Test void readyPreviewIsReadOnlyAndPublishUsesSameCheckedDraftAndSafety() {
    when(safety.current(CITY_ID)).thenReturn(Optional.of(publicSafety));
    DraftService.Preview preview = service.preview(CITY_ID,ACTOR,TOKEN,expected(),session);
    assertThat(preview.canPublish()).isTrue();assertThat(preview.violations()).isEmpty();assertThat(preview.editVersion()).isEqualTo(VERSION);
    verify(repository,never()).publish(anyLong(),anyLong(),any(),any());
    when(repository.publish(CITY_ID,ACTOR,before,publicSafety)).thenReturn(101L);when(cities.find(CITY_ID)).thenReturn(city());
    DraftService.Published published = service.publish(CITY_ID,ACTOR,TOKEN,expected(),session);
    assertThat(published.revisionId()).isEqualTo(101);assertThat(published.city().get("id").asString()).isEqualTo(CITY);
    verify(repository).publish(CITY_ID,ACTOR,before,publicSafety);
  }
  /** 사진 대체 문구가 없으면 미리보기에 누락 경로를 표시하고 실제 게시를 차단하는지 확인함. */
  @Test void incompletePhotoPreventsPublicationAndExplainsPreview() {
    ((ObjectNode)before.get("photos").get(0)).putNull("altText");when(safety.current(CITY_ID)).thenReturn(Optional.of(publicSafety));
    DraftService.Preview preview = service.preview(CITY_ID,ACTOR,TOKEN,expected(),session);
    assertThat(preview.canPublish()).isFalse();assertThat(preview.violations()).extracting(Violation::path).contains("/photos/0/altText");
    assertThatThrownBy(()->service.publish(CITY_ID,ACTOR,TOKEN,expected(),session)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("PUBLICATION_NOT_READY"));
    verify(repository,never()).publish(anyLong(),anyLong(),any(),any());verifyNoInteractions(cities);
  }
  /** 안전정보 초안이 있을 때 공개 안전정보가 바뀌면 충돌을 알리고 초안을 게시하거나 폐기하지 않는지 확인함. */
  @Test void changedSafetyStopsPublicationWithoutDiscardingDraft() {
    ((ObjectNode)before).set("safetyDraft",body("{\"revisionId\":\"9\",\"reviewState\":\"UNVERIFIED\",\"items\":[]}"));
    ((ObjectNode)publicSafety).put("revisionId","6");when(safety.current(CITY_ID)).thenReturn(Optional.of(publicSafety));
    assertThatThrownBy(()->service.publish(CITY_ID,ACTOR,TOKEN,expected(),session)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("SAFETY_CHANGED"));
    verify(repository,never()).publish(anyLong(),anyLong(),any(),any());verify(repository,never()).discard(anyLong(),anyLong(),any());
  }
  /** 요청한 초안 버전이 오래되면 안전정보를 조회하기 전에 게시를 중단하는지 확인함. */
  @Test void staleExpectedVersionStopsBeforeSafetyLookupAndPublication() {
    ObjectNode expected = (ObjectNode) expected();
    expected.put("expectedEditVersion","0");
    assertThatThrownBy(()->service.publish(CITY_ID,ACTOR,TOKEN,expected,session)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("DRAFT_VERSION_MISMATCH"));
    verifyNoInteractions(safety,cities);verify(repository,never()).publish(anyLong(),anyLong(),any(),any());
  }
}
