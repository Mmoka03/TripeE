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

@Tag("service")
class PhotoRightsTest {
  private final JsonMapper json = new JsonMapper();

  private ObjectNode by(String version) {
    return json.createObjectNode().put("sourceKind", "CC_BY").put("sourceUrl", "https://example.org/a")
        .put("creatorName", "작가").put("licenseName", "CC BY " + version)
        .put("licenseUrl", "https://creativecommons.org/licenses/by/" + version + "/")
        .putNull("usageNote").put("rightsConfirmed", true);
  }

  @ParameterizedTest
  @ValueSource(strings = {"1.0", "2.0", "2.5", "3.0", "4.0"})
  void acceptsOnlyMatchingOfficialAttributionVersion(String version) {
    assertThat(PhotoRights.verified(by(version)).sourceKind()).isEqualTo("CC_BY");
    assertThatThrownBy(() -> PhotoRights.verified(by(version).put("licenseUrl",
        "https://creativecommons.org/licenses/by/4.1/"))).isInstanceOf(ApiException.class);
  }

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
