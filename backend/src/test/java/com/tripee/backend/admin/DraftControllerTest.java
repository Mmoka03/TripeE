package com.tripee.backend.admin;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.service.admin.DraftService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import static com.tripee.backend.admin.AdminMockFixtures.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class DraftControllerTest extends AdminHttpTestBase {
  static final String PATH=CITY_PATH+"/draft";
  @Test void createAndReadReturnStringVersionsAndStrongValidator() throws Exception {
    Versioned<JsonNode> response = new Versioned<>(fixture("draft"),"\"draft-101-v1\"");
    when(drafts.create(CITY_ID,ACTOR,TOKEN,session)).thenReturn(response);
    when(drafts.find(CITY_ID,ACTOR,TOKEN,session)).thenReturn(response);
    mvc.perform(lease(post(PATH))).andExpect(status().isCreated()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("Location",PATH)).andExpect(header().string("ETag",response.version())).andExpect(jsonPath("$.editVersion").value(VERSION));
    mvc.perform(lease(get(PATH))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("ETag",response.version())).andExpect(jsonPath("$.cityId").value(CITY));
    verify(drafts).create(CITY_ID,ACTOR,TOKEN,session);verify(drafts).find(CITY_ID,ACTOR,TOKEN,session);
  }
  @Test void replaceAndReviewForwardEntireJsonAndOwnershipContext() throws Exception {
    JsonNode write = fixture("write");
    Versioned<JsonNode> response = new Versioned<>(fixture("draft"),"\"draft-new\"");
    when(drafts.replace(CITY_ID,ACTOR,TOKEN,"\"old\"",write,session)).thenReturn(response);
    mvc.perform(lease(put(PATH)).header("If-Match","\"old\"").contentType("application/json").content(write.toString()))
        .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("ETag",response.version())).andExpect(jsonPath("$.contentItems[0].sources[0].checkedBy.id").value("3"));
    verify(drafts).replace(CITY_ID,ACTOR,TOKEN,"\"old\"",write,session);
    JsonNode review = body("{\"expectedRevisionId\":\"101\",\"expectedEditVersion\":\""+VERSION+"\",\"reviewedPublicSafetyRevisionId\":null,\"safety\":{\"reviewState\":\"UNVERIFIED\",\"items\":[]}}");
    when(drafts.reviewSafety(CITY_ID,ACTOR,TOKEN,review,session)).thenReturn(response);
    mvc.perform(lease(post(PATH+"/safety-reviews")).contentType("application/json").content(review.toString())).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("ETag",response.version()));
    verify(drafts).reviewSafety(CITY_ID,ACTOR,TOKEN,review,session);
  }
  @Test void previewAndPublishUseExpectedVersionAndLocation() throws Exception {
    JsonNode expected = body("{\"expectedRevisionId\":\"101\",\"expectedEditVersion\":\""+VERSION+"\"}");
    when(drafts.preview(CITY_ID,ACTOR,TOKEN,expected,session)).thenReturn(new DraftService.Preview(CITY,"101",VERSION,fixture("safety"),fixture("draft"),true,List.of()));
    mvc.perform(lease(post(PATH+"/preview")).contentType("application/json").content(expected.toString()))
        .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.canPublish").value(true)).andExpect(jsonPath("$.editVersion").value(VERSION)).andExpect(jsonPath("$.violations").isEmpty());
    verify(drafts).preview(CITY_ID,ACTOR,TOKEN,expected,session);
    when(drafts.publish(CITY_ID,ACTOR,TOKEN,expected,session)).thenReturn(new DraftService.Published(fixture("city"),101));
    mvc.perform(lease(post(PATH+"/publications")).contentType("application/json").content(expected.toString()))
        .andExpect(status().isCreated()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("Location",CITY_PATH+"/revisions/101")).andExpect(jsonPath("$.id").value(CITY));
    verify(drafts).publish(CITY_ID,ACTOR,TOKEN,expected,session);
  }
  @Test void discardForwardsValidatorAndReturnsNoBody() throws Exception {
    mvc.perform(lease(delete(PATH)).header("If-Match","\"old\"")).andExpect(status().isNoContent()).andExpect(content().string(""));
    verify(drafts).discard(CITY_ID,ACTOR,TOKEN,"\"old\"",session);
  }
  @ParameterizedTest @CsvSource({"404,DRAFT_NOT_FOUND","409,DRAFT_VERSION_MISMATCH","409,SAFETY_CHANGED","412,RESOURCE_VERSION_MISMATCH","422,VALIDATION_FAILED","428,PRECONDITION_REQUIRED"})
  void writeFailuresPreserveProblemContract(int status,String code) throws Exception {
    when(drafts.replace(eq(CITY_ID),eq(ACTOR),eq(TOKEN),isNull(),any(),same(session))).thenThrow(new ApiException(HttpStatus.valueOf(status),code,"초안 오류"));
    mvc.perform(lease(put(PATH)).contentType("application/json").content("{}" )).andExpect(problem(status,code,PATH));
  }
}
