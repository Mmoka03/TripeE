package com.tripee.backend.admin;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository.Asset;
import com.tripee.backend.service.admin.PhotoService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;
import static com.tripee.backend.admin.AdminMockFixtures.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
/** 사진 업로드 요청을 서비스 인자로 변환하는 과정과 등록 후 조회 응답을 검증함. */
class PhotoControllerTest extends AdminHttpTestBase {
  static final String PATH=CITY_PATH+"/photo-assets";
  static final String METADATA="{\"sourceUrl\":\"https://example.com/photo\",\"creatorName\":null,\"licenseName\":null,\"licenseUrl\":null,\"usageNote\":\"fixture\",\"rightsConfirmed\":true}";
  /**
   * 파일 내용의 디코딩 없이 멀티파트 요청 바인딩을 검사할 수 있도록 모의 첨부 파일을 만듦.
   *
   * @return 파일 이름과 PNG 미디어 유형을 설정한 테스트용 파일 파트
   */
  MockMultipartFile file(){return new MockMultipartFile("file","test.png","image/png",new byte[]{1,2,3});}
  /**
   * 정상 또는 잘못된 JSON을 사진의 권리 정보로 전송할 수 있게 함.
   *
   * @param json 메타데이터 파트에 담을 JSON 문자열
   * @return UTF-8로 인코딩한 JSON 파트
   */
  MockMultipartFile metadata(String json){return new MockMultipartFile("metadata","metadata.json","application/json",json.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
  /** 첨부 파일과 메타데이터가 편집권 정보와 함께 전달되고 등록 응답의 사진을 목록에서 조회할 수 있는지 확인함. */
  @Test void multipartPartsBindToServiceAndReturnAssetLocation() throws Exception {
    // 바이트 디코딩은 PhotoServiceTest 담당. 이 테스트는 multipart 바인딩 담당임.
    Asset asset = new JsonMapper().treeToValue(fixture("photo"),Asset.class);
    when(photos.upload(eq(CITY_ID),eq(ACTOR),eq(TOKEN),same(session),any(),eq(body(METADATA)),isNull())).thenReturn(asset);
    mvc.perform(lease(multipart(PATH).file(file()).file(metadata(METADATA))))
        .andExpect(status().isCreated()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("Location","/api/v1/media/photo-assets/11")).andExpect(jsonPath("$.cityId").value(CITY));
    verify(photos).upload(eq(CITY_ID),eq(ACTOR),eq(TOKEN),same(session),argThat(f->f.getOriginalFilename().equals("test.png") && f.getSize()==3),eq(body(METADATA)),isNull());
    when(photos.list(CITY_ID,ACTOR,TOKEN,session)).thenReturn(new PhotoService.Items<>(List.of(asset)));
    mvc.perform(lease(get(PATH))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items[0].id").value("11"));
    verify(photos).list(CITY_ID,ACTOR,TOKEN,session);
  }
  /**
   * 파일이나 메타데이터가 누락되거나 JSON이 손상된 요청은 서비스 호출 전에 400으로 거절되는지 확인함.
   *
   * @param kind 생략할 파일·메타데이터 파트 또는 JSON 구문 오류를 구분하는 값
   */
  @ParameterizedTest @ValueSource(strings={"file","metadata","malformed"})
  void missingAndMalformedPartsNeverReachPhotoService(String kind) throws Exception {
    MockMultipartHttpServletRequestBuilder request = multipart(PATH);
    if(!kind.equals("file"))request.file(file());
    if(!kind.equals("metadata"))request.file(metadata(kind.equals("malformed") ? "{" : METADATA));
    mvc.perform(lease(request)).andExpect(problem(400,"MALFORMED_REQUEST",PATH));verifyNoInteractions(photos);
  }
  /** 로그인한 관리자라도 편집권 토큰이 없으면 사진 등록을 시작할 수 없는지 확인함. */
  @Test void multipartWithoutLeaseIsRejectedBeforeService() throws Exception {
    mvc.perform(auth(multipart(PATH).file(file()).file(metadata(METADATA))))
        .andExpect(problem(400,"MALFORMED_REQUEST",PATH));verifyNoInteractions(photos);
  }
  /** 멀티파트 대신 JSON 본문을 전송하면 업로드 서비스 호출 없이 415를 반환하는지 확인함. */
  @Test void nonMultipartUploadIsRejectedBeforeService() throws Exception {
    mvc.perform(lease(post(PATH)).contentType("application/json").content("{}")).andExpect(problem(415,"UNSUPPORTED_MEDIA_TYPE",PATH));verifyNoInteractions(photos);
  }
  /**
   * 편집권 충돌, 용량 초과, 입력 검증 실패에 대해 서비스의 상태와 오류 코드가 응답에 유지되는지 확인함.
   *
   * @param status 업로드 실패에 대응하는 HTTP 상태
   * @param code 예외에서 응답까지 보존되어야 할 오류 코드
   */
  @ParameterizedTest @CsvSource({"409,EDIT_LOCK_NOT_OWNED","413,PAYLOAD_TOO_LARGE","422,VALIDATION_FAILED"})
  void uploadServiceErrorsKeepProblemDetails(int status,String code) throws Exception {
    when(photos.upload(eq(CITY_ID),eq(ACTOR),eq(TOKEN),same(session),any(),any(),isNull())).thenThrow(new ApiException(HttpStatus.valueOf(status),code,"사진 등록 실패"));
    mvc.perform(lease(multipart(PATH).file(file()).file(metadata(METADATA)))).andExpect(problem(status,code,PATH));
  }
}
