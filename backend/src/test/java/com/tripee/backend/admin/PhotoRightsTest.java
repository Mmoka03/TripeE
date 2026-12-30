package com.tripee.backend.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.jdbc.PhotoRetentionRepository;
import com.tripee.backend.service.admin.PhotoRetentionService;
import com.tripee.backend.service.admin.PhotoRights;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 사진 출처 유형별 권리 확인 조건과 증빙 보존 기간 설정에 따른 정리 범위를 검증함. */
@Tag("service")
class PhotoRightsTest {
  private final JsonMapper json = new JsonMapper();

  /**
   * 버전별 CC BY 라이선스 이름과 공식 주소를 짝지어 권리 입력을 만듦.
   *
   * @param version 지원 여부를 확인할 라이선스 버전
   * @return 해당 버전의 저작자 표시 라이선스 메타데이터
   */
  private ObjectNode by(String version) {
    return json.createObjectNode().put("sourceKind", "CC_BY").put("sourceUrl", "https://example.org/a")
        .put("creatorName", "작가").put("licenseName", "CC BY " + version)
        .put("licenseUrl", "https://creativecommons.org/licenses/by/" + version + "/")
        .putNull("usageNote").put("rightsConfirmed", true);
  }

  /**
   * 지원하는 CC BY 버전별 공식 URL은 허용하고 4.1 URL은 거부하는지 확인함.
   *
   * @param version 공식 URL과 지원하지 않는 주소를 대조할 CC BY 버전
   */
  @ParameterizedTest
  @ValueSource(strings = {"1.0", "2.0", "2.5", "3.0", "4.0"})
  void acceptsOnlyMatchingOfficialAttributionVersion(String version) {
    assertThat(PhotoRights.verified(by(version)).sourceKind()).isEqualTo("CC_BY");
    assertThatThrownBy(() -> PhotoRights.verified(by(version).put("licenseUrl",
        "https://creativecommons.org/licenses/by/4.1/"))).isInstanceOf(ApiException.class);
  }

  /** 미승인 라이선스, 검수 정보 누락, 내부 저장 키 삽입과 잘못된 출처 주소를 권리 검증에서 거절하는지 확인함. */
  @Test
  void refusesUnapprovedOrUnverifiedLicensesAndForgedAttributes() {
    ObjectNode old = by("2.5");
    old.remove("sourceKind");
    for (ObjectNode data : new ObjectNode[]{old, by("4.1"), by("2.5").putNull("creatorName"),
        by("2.5").put("licenseName", "CC BY-SA 2.5"), by("2.5").put("rightsConfirmed", false),
        by("2.5").put("originalKey", "secret"), by("2.5").put("workTitle", "가".repeat(501)),
        by("2.5").put("sourceUrl", "https://a@example.org"), by("2.5").putNull("sourceUrl")}) {
      assertThatThrownBy(() -> PhotoRights.verified(data)).isInstanceOfSatisfying(ApiException.class,
          error -> assertThat(error.code()).isEqualTo("VALIDATION_FAILED"));
    }
  }

  /** 직접 촬영 사진에는 촬영자와 이용 근거 메모가 필요하고 외부 라이선스를 함께 기재할 수 없음을 확인함. */
  @Test
  void selfRequiresCreatorAndProofAndMustNotReuseExternalLicense() {
    ObjectNode data = by("2.5").put("sourceKind", "SELF").putNull("sourceUrl").put("usageNote", "원본 보유");
    assertThatThrownBy(() -> PhotoRights.verified(data)).isInstanceOf(ApiException.class);
    data.putNull("licenseName").putNull("licenseUrl");
    assertThat(PhotoRights.verified(data).sourceUrl()).isNull();
    assertThatThrownBy(() -> PhotoRights.verified(data.putNull("usageNote"))).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> PhotoRights.verified(data.put("usageNote", "원본 보유").putNull("creatorName")))
        .isInstanceOf(ApiException.class);
  }

  /** 보존 기간이 0이면 연결되지 않은 사진만 정리하고 증빙의 만료 여부는 조회하지 않는지 확인함. */
  @Test
  void noConfiguredRetentionPeriodStillCleansOrphansButDoesNotScanEvidence() {
    PhotoRetentionRepository repository = mock(PhotoRetentionRepository.class);
    var ref = new PhotoRetentionRepository.Ref(10, 1);
    when(repository.unlinked()).thenReturn(java.util.List.of(ref));
    new PhotoRetentionService(repository, 0).cleanup();
    verify(repository).removeUnlinked(ref);
    verify(repository, never()).expired(anyInt());
    verify(repository, never()).removeExpired(any(), anyInt());
  }
}
