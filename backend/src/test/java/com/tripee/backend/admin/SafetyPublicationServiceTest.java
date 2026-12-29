package com.tripee.backend.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.*;
import com.tripee.backend.service.admin.*;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import static com.tripee.backend.admin.AdminMockFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("service")
class SafetyPublicationServiceTest {
  final SafetyRepository repository=mock(SafetyRepository.class);
  final DraftRepository drafts=mock(DraftRepository.class);
  final EditLockRepository locks=mock(EditLockRepository.class);
  final TransactionTemplate transactions=mock(TransactionTemplate.class);
  final SafetyService service=new SafetyService(repository,drafts,locks,new DraftWriteValidator(),new PublicationValidator(),transactions,Clock.fixed(NOW,ZoneOffset.UTC));
  final MockHttpSession session=new MockHttpSession();
  final JsonNode before=fixture("safety");
  final JsonNode input=body("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}");
  static final String ETAG="\"safety-"+CITY+"-5\"";
  @SuppressWarnings("unchecked")
  @BeforeEach void prepare() {
    session.setAttribute(AdminSession.ATTRIBUTE,new AdminSession("3","테스트 관리자",NOW));
    when(transactions.execute(any())).thenAnswer(call->((TransactionCallback<Object>)call.getArgument(0)).doInTransaction(null));
    when(repository.current(CITY_ID)).thenReturn(Optional.of(before));
  }
  @Test void validIndependentPublishChecksPersistedViewBeforeAudit() {
    ObjectNode after = (ObjectNode) fixture("safety");
    after.put("revisionId","6");
    when(repository.current(CITY_ID)).thenReturn(Optional.of(before),Optional.of(after));
    when(drafts.createPublishedSafety(CITY_ID,ACTOR,5L,input)).thenReturn(6L);
    Versioned<JsonNode> result = service.publish(CITY_ID,ACTOR,ETAG,input,session);
    assertThat(result.version()).isEqualTo("\"safety-"+CITY+"-6\"");assertThat(result.value()).isEqualTo(after);
    InOrder order = inOrder(locks,repository,drafts);
    order.verify(locks).lockCity(CITY_ID);order.verify(repository).current(CITY_ID);
    order.verify(drafts).createPublishedSafety(CITY_ID,ACTOR,5L,input);order.verify(repository).current(CITY_ID);
    order.verify(drafts).auditSafety(CITY_ID,ACTOR,6L,before,after);
  }
  @Test void invalidInputStopsBeforeCreatingRevision() {
    JsonNode invalid = body("{\"reviewState\":\"UNKNOWN\",\"items\":[]}");
    assertThatThrownBy(()->service.publish(CITY_ID,ACTOR,ETAG,invalid,session)).isInstanceOf(ApiException.class);
    verifyNoInteractions(drafts);
  }
  @Test void failedPublicationValidationCannotCreateSuccessfulAudit() {
    ObjectNode after = (ObjectNode) fixture("safety");
    after.put("revisionId","6").put("reviewState","CHECKED");
    when(repository.current(CITY_ID)).thenReturn(Optional.of(before),Optional.of(after));
    when(drafts.createPublishedSafety(CITY_ID,ACTOR,5L,input)).thenReturn(6L);
    assertThatThrownBy(()->service.publish(CITY_ID,ACTOR,ETAG,input,session))
        .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    verify(drafts,never()).auditSafety(anyLong(),anyLong(),anyLong(),any(),any());
    // 목 TransactionTemplate은 실제 롤백을 입증하지 않음. DB 원자성은 PostgreSQL 검사 담당임.
  }
  @Test void missingCityStopsBeforeCreatingRevision() {
    when(repository.current(CITY_ID)).thenReturn(Optional.empty());
    assertThatThrownBy(()->service.publish(CITY_ID,ACTOR,ETAG,input,session))
        .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CITY_NOT_FOUND"));
    verifyNoInteractions(drafts);
  }
  @ParameterizedTest @ValueSource(strings={"PARTIAL","CHECKED"})
  void verifiedMultipleSafetyItemsCanPublish(String state) {
    JsonNode first = body("""
      {"id":"31","kind":"LOCAL_CAUTION","assessment":"CAUTION","officialLevel":null,
       "scopeType":"CITY","originalScopeText":"도시","cityCoverage":"WHOLE_CITY",
       "cityScopeNote":"전역","title":"주의사항","body":"본문","displayOrder":1,
       "effectiveFrom":null,"effectiveUntil":null,"sources":[]}
      """);
    ((ObjectNode)first).set("sources",fixture("draft").get("contentItems").get(0).get("sources"));
    ObjectNode after = (ObjectNode) fixture("safety");
    after.put("revisionId","6").put("reviewState",state);
    ArrayNode items = new tools.jackson.databind.json.JsonMapper().createArrayNode().add(first);
    if(state.equals("CHECKED")) {
      ObjectNode official = (ObjectNode) body(first.toString());
      official.put("id","32").put("kind","OFFICIAL_ADVISORY").put("assessment","NOT_ISSUED").put("displayOrder",2);
      items.add(official);
    }
    after.set("items",items);
    // 쓰기 DTO에는 서버가 관리하는 항목 ID·확인자·확인일을 보내지 않음.
    ArrayNode writeItems = new tools.jackson.databind.json.JsonMapper().createArrayNode();
    for(JsonNode item:items) {
      ObjectNode write = (ObjectNode) body(item.toString());
      write.remove("id");
      write.set("sources",body("[{\"sourceDocumentId\":\"7\",\"evidenceNote\":\"확인\",\"reviewAction\":\"CONFIRM\"}]"));
      writeItems.add(write);
    }
    ObjectNode input = (ObjectNode) body("{\"reviewState\":\""+state+"\",\"items\":[]}");
    input.set("items",writeItems);
    when(repository.current(CITY_ID)).thenReturn(Optional.of(before),Optional.of(after));
    when(drafts.createPublishedSafety(CITY_ID,ACTOR,5L,input)).thenReturn(6L);
    assertThat(service.publish(CITY_ID,ACTOR,ETAG,input,session).value()).isEqualTo(after);
    verify(drafts).auditSafety(CITY_ID,ACTOR,6L,before,after);
  }

}
