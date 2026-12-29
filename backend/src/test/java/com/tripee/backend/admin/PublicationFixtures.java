package com.tripee.backend.admin;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import javax.imageio.ImageIO;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** 도시 게시·안전정보·사진 권리 통합 테스트에서 사용하는 세션과 입력 데이터를 생성함. */
public final class PublicationFixtures {
  private PublicationFixtures() {}

  /** 테스트마다 편집권이 서로 섞이지 않도록 관리자 A의 새 로그인 세션을 생성함. */
  public static MockHttpSession editor() {
    return AdminTestSessions.authenticated("1", "A");
  }

  /**
   * 일반 콘텐츠 네 종류에 출처를 연결하고 전달받은 순서대로 사진을 배치함.
   * 안전 초안은 비워 두어 각 테스트에서 독립 게시와 재검토 상황을 따로 구성할 수 있게 함.
   */
  public static ObjectNode draft(ObjectMapper json, String source, long... photos) {
    ObjectNode input = (ObjectNode) json.readTree("""
        {"nameKo":"교토","nameEn":"Kyoto","coordinates":{"latitude":35,"longitude":135},
         "tagline":"일반 문안","tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
        """);
    for (int i = 0; i < photos.length; i++) {
      input.withArray("photos").addObject().put("photoAssetId", Long.toString(photos[i])).put("displayOrder", i + 1)
          .put("altText", "교토").putNull("caption").put("focusX", 25).put("focusY", 70);
    }
    for (String kind : List.of("EXPERIENCE", "VISIT_PERIOD", "ARRIVAL", "LOCAL_TRANSPORT")) {
      input.withArray("contentItems").addObject().putNull("id").put("kind", kind).put("title", kind)
          .put("body", "본문").put("displayOrder", 1).put("isSelected", true).putArray("sources")
          .addObject().put("sourceDocumentId", source).put("evidenceNote", "근거").put("reviewAction", "CONFIRM");
    }
    return input;
  }

  /** 미리보기와 게시가 같은 초안을 대상으로 하는지 확인할 리비전 ID와 편집 버전을 추출함. */
  public static ObjectNode expectedVersion(ObjectMapper json, JsonNode draft) {
    return json.createObjectNode().put("expectedRevisionId", draft.get("revisionId").asString())
        .put("expectedEditVersion", draft.get("editVersion").asString());
  }

  /** 원본을 보유한 직접 촬영 사진의 권리 확인 정보를 생성함. */
  public static JsonNode self(ObjectMapper json, String creator) {
    return json.createObjectNode().put("sourceKind", "SELF").putNull("sourceUrl").put("creatorName", creator)
        .putNull("licenseName").putNull("licenseUrl").put("usageNote", "원본 보유").put("rightsConfirmed", true);
  }

  /** 한 픽셀의 색만 바꿔 파일명이 같아도 바이트로 원본과 각 검수 증빙을 구분할 수 있게 함. */
  public static MockMultipartFile png(int color) throws IOException {
    var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
    image.setRGB(0, 0, color);
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(image, "png", bytes);
    return new MockMultipartFile("file", "photo.png", "image/png", bytes.toByteArray());
  }
}
