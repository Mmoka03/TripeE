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
  /** 게시 시나리오에 사용할 입력과 세션을 정적 메서드로 생성함. */
  private PublicationFixtures() {}

  /**
   * 테스트마다 편집권이 서로 섞이지 않도록 관리자 A의 새 로그인 세션을 생성함.
   *
   * @return 관리자 ID 1로 인증되어 편집권을 새로 연결할 수 있는 세션
   */
  public static MockHttpSession editor() {
    return AdminTestSessions.authenticated("1", "A");
  }

  /**
   * 일반 콘텐츠 네 종류에 출처를 연결하고 전달받은 순서대로 사진을 배치함.
   * 안전 초안은 비워 두어 각 테스트에서 독립 게시와 재검토 상황을 따로 구성할 수 있게 함.
   *
   * @param json 저장 요청의 JSON 트리를 만들 매퍼
   * @param source 필수 콘텐츠마다 근거로 연결할 등록 문서 ID
   * @param photos 표시 순서에 따라 연결할 사진 자산 ID
   * @return 일반 콘텐츠와 사진이 있고 안전정보는 아직 수정하지 않은 초안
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

  /**
   * 미리보기와 게시가 같은 초안을 대상으로 하는지 확인할 리비전 ID와 편집 버전을 추출함.
   *
   * @param json 게시 조건 객체를 만들 JSON 매퍼
   * @param draft 저장 후 반환된 초안 본문
   * @return 미리보기와 게시 요청에 넣을 두 버전 필드
   */
  public static ObjectNode expectedVersion(ObjectMapper json, JsonNode draft) {
    return json.createObjectNode().put("expectedRevisionId", draft.get("revisionId").asString())
        .put("expectedEditVersion", draft.get("editVersion").asString());
  }

  /**
   * 원본을 보유한 직접 촬영 사진의 권리 확인 정보를 생성함.
   *
   * @param json 사진 메타데이터를 작성할 JSON 매퍼
   * @param creator 직접 촬영한 사람의 이름
   * @return 촬영자와 이용 근거를 확인한 사진 권리 입력
   */
  public static JsonNode self(ObjectMapper json, String creator) {
    return json.createObjectNode().put("sourceKind", "SELF").putNull("sourceUrl").put("creatorName", creator)
        .putNull("licenseName").putNull("licenseUrl").put("usageNote", "원본 보유").put("rightsConfirmed", true);
  }

  /**
   * 한 픽셀의 색만 바꿔 파일명이 같아도 바이트로 원본과 각 검수 증빙을 구분할 수 있게 함.
   *
   * @param color 왼쪽 위 픽셀에 기록할 RGB 값
   * @return 실제 PNG 바이트를 포함하는 2×2 픽셀의 모의 파일
   */
  public static MockMultipartFile png(int color) throws IOException {
    var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
    image.setRGB(0, 0, color);
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(image, "png", bytes);
    return new MockMultipartFile("file", "photo.png", "image/png", bytes.toByteArray());
  }
}
