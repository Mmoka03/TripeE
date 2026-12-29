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
  JsonNode expected(){return body("{\"expectedRevisionId\":\"101\",\"expectedEditVersion\":\""+VERSION+"\"}");}

  @SuppressWarnings("unchecked")
  @BeforeEach void prepare() {
    session.setAttribute(AdminSession.ATTRIBUTE,new AdminSession("3","테스트 관리자",NOW));
    when(locks.withLease(eq(CITY_ID),eq(ACTOR),eq(TOKEN),same(session),any())).thenAnswer(call->((Supplier<Object>)call.getArgument(4)).get());
    when(repository.find(CITY_ID)).thenReturn(Optional.of(before));
  }
  @Test void validWholeReplacementReturnsNewDatabaseVersion() {
    JsonNode input = fixture("write");
    ObjectNode after = (ObjectNode) fixture("draft");
    after.put("editVersion","9007199254740994");
    when(repository.find(CITY_ID)).thenReturn(Optional.of(before),Optional.of(after));
    Versioned<JsonNode> result = service.replace(CITY_ID,ACTOR,TOKEN,ETAG,input,session);
    assertThat(result.value()).isEqualTo(after);assertThat(result.version()).isEqualTo("\"draft-101-9007199254740994\"");
    verify(repository).replace(CITY_ID,ACTOR,before,input);
  }
  @ParameterizedTest @CsvSource({"NULL,PRECONDITION_REQUIRED","weak,MALFORMED_REQUEST","stale,RESOURCE_VERSION_MISMATCH"})
  void invalidValidatorsStopReplaceBeforeWriting(String kind,String code) {
    String validator=kind.equals("NULL") ? null : kind.equals("weak") ? "W/"+ETAG : "\"draft-stale\"";
    assertThatThrownBy(()->service.replace(CITY_ID,ACTOR,TOKEN,validator,fixture("write"),session))
        .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo(code));
    verify(repository,never()).replace(anyLong(),anyLong(),any(),any());
  }
  @Test void malformedWholeDraftCannotReachWriteRepository() {
    JsonNode input = fixture("write");
    ((ArrayNode)input.get("tagIds")).add("2");
    assertThatThrownBy(()->service.replace(CITY_ID,ACTOR,TOKEN,ETAG,input,session))
        .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    verify(repository,never()).replace(anyLong(),anyLong(),any(),any());
  }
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
  @Test void incompletePhotoPreventsPublicationAndExplainsPreview() {
    ((ObjectNode)before.get("photos").get(0)).putNull("altText");when(safety.current(CITY_ID)).thenReturn(Optional.of(publicSafety));
    DraftService.Preview preview = service.preview(CITY_ID,ACTOR,TOKEN,expected(),session);
    assertThat(preview.canPublish()).isFalse();assertThat(preview.violations()).extracting(Violation::path).contains("/photos/0/altText");
    assertThatThrownBy(()->service.publish(CITY_ID,ACTOR,TOKEN,expected(),session)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("PUBLICATION_NOT_READY"));
    verify(repository,never()).publish(anyLong(),anyLong(),any(),any());verifyNoInteractions(cities);
  }
  @Test void changedSafetyStopsPublicationWithoutDiscardingDraft() {
    ((ObjectNode)before).set("safetyDraft",body("{\"revisionId\":\"9\",\"reviewState\":\"UNVERIFIED\",\"items\":[]}"));
    ((ObjectNode)publicSafety).put("revisionId","6");when(safety.current(CITY_ID)).thenReturn(Optional.of(publicSafety));
    assertThatThrownBy(()->service.publish(CITY_ID,ACTOR,TOKEN,expected(),session)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("SAFETY_CHANGED"));
    verify(repository,never()).publish(anyLong(),anyLong(),any(),any());verify(repository,never()).discard(anyLong(),anyLong(),any());
  }
  @Test void staleExpectedVersionStopsBeforeSafetyLookupAndPublication() {
    ObjectNode expected = (ObjectNode) expected();
    expected.put("expectedEditVersion","0");
    assertThatThrownBy(()->service.publish(CITY_ID,ACTOR,TOKEN,expected,session)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("DRAFT_VERSION_MISMATCH"));
    verifyNoInteractions(safety,cities);verify(repository,never()).publish(anyLong(),anyLong(),any(),any());
  }
}
