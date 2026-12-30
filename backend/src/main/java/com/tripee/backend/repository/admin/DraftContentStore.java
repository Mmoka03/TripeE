package com.tripee.backend.repository.admin;

import com.tripee.backend.common.exception.ApiException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;

/** 태그·사진·콘텐츠 및 출처 교체를 호출자의 도시 잠금 트랜잭션에서 수행함. */
@Repository
@Profile("postgres")
class DraftContentStore {
  private final JdbcClient jdbc;
  private final DraftSourceStore sourceStore;

  /**
   * 일반 초안에 속한 항목과 연결 정보를 함께 교체하도록 구성함.
   *
   * @param jdbc 호출자의 트랜잭션에 참여하는 JDBC 클라이언트
   * @param sourceStore 출처 문서 확인과 검수 이력 연결을 담당하는 저장소
   */
  DraftContentStore(JdbcClient jdbc, DraftSourceStore sourceStore) {
    this.jdbc = jdbc;
    this.sourceStore = sourceStore;
  }

  /**
   * 초안 전체 교체 시 태그·사진·출처를 검증하고 표시 순서 교환이 가능하도록 순서의 유일성 검사를 지연함.
   * 이전 문구의 검토 결과가 새 문구에 적용되지 않도록 제목·본문·종류와 근거가 같을 때만 {@code KEEP}으로 확인 기록을 유지함.
   *
   * @param cityId 대상 도시 ID
   * @param revision 교체할 일반 초안의 리비전 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param before 변경 전 초안 전체와 검수 정보
   * @param input 서비스가 구조를 검증한 전체 초안 교체 요청
   * @throws ApiException 초안에 연결할 항목의 참조가 유효하지 않은 경우
   * @see "docs/backend/api-v1.md §6 초안 저장 계약"
   */
  void replace(long cityId, long revision, long actorId, JsonNode before, JsonNode input) {
    // 이미 연결된 비활성 태그의 유지는 허용하되 다른 초안에서 새로 가져오는 것은 거부함.
    for (int i = 0; i < input.get("tagIds").size(); i++) {
      JsonNode tag = input.get("tagIds").get(i);
      long tagId = Long.parseLong(tag.asString());
      boolean valid = jdbc.sql("""
          SELECT EXISTS(SELECT 1 FROM tag t WHERE t.id=:id AND
            (t.is_active OR EXISTS(SELECT 1 FROM revision_tag rt WHERE rt.revision_id=:revision AND rt.tag_id=t.id)))
          """).param("id", tagId).param("revision", revision).query(Boolean.class).single();
      if (!valid) throw invalid("/tagIds/" + i, "태그를 확인해 주세요.");
    }
    for (int i = 0; i < input.get("photos").size(); i++) {
      JsonNode photo = input.get("photos").get(i);
      boolean valid = jdbc.sql("SELECT EXISTS(SELECT 1 FROM photo_asset WHERE id=:id AND city_id=:city)")
          .param("id", Long.parseLong(photo.get("photoAssetId").asString()))
          .param("city", cityId).query(Boolean.class).single();
      if (!valid) throw invalid("/photos/" + i + "/photoAssetId", "사진 소속 도시를 확인해 주세요.");
    }
    List<Long> existingIds = jdbc.sql("SELECT id FROM content_item WHERE revision_id=:revision")
        .param("revision", revision).query(Long.class).list();
    Set<Long> sourceIds = sourceStore.existingIds(input.get("contentItems"));
    HashSet<Long> keptIds = new HashSet<>();
    for (int i = 0; i < input.get("contentItems").size(); i++) {
      JsonNode item = input.get("contentItems").get(i);
      if (!item.get("id").isNull()) {
        long itemId = Long.parseLong(item.get("id").asString());
        if (!existingIds.contains(itemId)) throw invalid("/contentItems/" + i + "/id", "초안 콘텐츠 ID를 확인해 주세요.");
        keptIds.add(itemId);
      }
      for (int j = 0; j < item.get("sources").size(); j++) {
        JsonNode source = item.get("sources").get(j);
        boolean valid = sourceIds.contains(Long.parseLong(source.get("sourceDocumentId").asString()));
        if (!valid) throw invalid("/contentItems/" + i + "/sources/" + j + "/sourceDocumentId", "출처를 확인해 주세요.");
      }
    }
    // 순서를 서로 바꿀 때 중간에 같은 번호가 될 수 있어 두 순서 제약만 커밋 시점에 검사함.
    jdbc.sql("SET CONSTRAINTS tripee.uq_content_order, tripee.uq_revision_photo_order DEFERRED").update();
    jdbc.sql("DELETE FROM revision_tag WHERE revision_id=:revision").param("revision", revision).update();
    for (JsonNode tag : input.get("tagIds")) {
      jdbc.sql("INSERT INTO revision_tag(revision_id,tag_id) VALUES (:revision,:tag)")
          .param("revision", revision).param("tag", Long.parseLong(tag.asString())).update();
    }
    jdbc.sql("DELETE FROM revision_photo WHERE revision_id=:revision").param("revision", revision).update();
    // 순서가 바뀌어도 사진 ID로 기존 초점을 복원함. 처음 연결하는 사진은 중앙을 사용함.
    HashMap<String, JsonNode> existingPhotos = new HashMap<>();
    for (JsonNode photo : before.get("photos")) existingPhotos.put(photo.at("/asset/id").asString(), photo);
    for (JsonNode photo : input.get("photos")) {
      JsonNode focus = photo.has("focusX") ? photo : existingPhotos.get(photo.get("photoAssetId").asString());
      jdbc.sql("""
          INSERT INTO revision_photo(revision_id,photo_asset_id,display_order,alt_text,caption,focus_x,focus_y)
          VALUES (:revision,:asset,:position,:alt,:caption,:x,:y)
          """).param("revision", revision).param("asset", Long.parseLong(photo.get("photoAssetId").asString()))
          .param("x", focus == null ? 50 : focus.get("focusX").asInt())
          .param("y", focus == null ? 50 : focus.get("focusY").asInt())
          .param("position", photo.get("displayOrder").asInt())
          .param("alt", nullable(photo.get("altText")), java.sql.Types.VARCHAR)
          .param("caption", nullable(photo.get("caption")), java.sql.Types.VARCHAR).update();
    }
    // 전체 교체 요청에서 빠진 항목은 이 초안에서만 제거해 현재 공개본을 유지함.
    for (long old : existingIds) {
      if (!keptIds.contains(old)) jdbc.sql("DELETE FROM content_item WHERE id=:id").param("id", old).update();
    }
    for (JsonNode item : input.get("contentItems")) {
      Long oldId = item.get("id").isNull() ? null : Long.parseLong(item.get("id").asString());
      JsonNode old = null;
      if (oldId != null) {
        for (JsonNode candidate : before.get("contentItems")) {
          if (candidate.get("id").asString().equals(oldId.toString())) old = candidate;
        }
      }
      // 표시 순서와 삽화만 바꾼 경우에는 기존 근거의 확인 시각을 유지할 수 있음.
      boolean unchanged = old != null && old.get("kind").equals(item.get("kind"))
          && old.get("title").equals(item.get("title")) && old.get("body").equals(item.get("body"));
      String illustration = item.hasNonNull("illustrationCode") ? item.get("illustrationCode").asString() : null;
      long itemId;
      if (oldId == null) {
        itemId = jdbc.sql("""
            INSERT INTO content_item(revision_id,kind,title,body,display_order,is_selected,illustration_code)
            VALUES (:revision,:kind,:title,:body,:position,:selected,:illustration) RETURNING id
            """).param("revision", revision).param("kind", item.get("kind").asString())
            .param("illustration", illustration, java.sql.Types.VARCHAR)
            .param("title", nullable(item.get("title")), java.sql.Types.VARCHAR)
            .param("body", nullable(item.get("body")), java.sql.Types.VARCHAR)
            .param("position", item.get("displayOrder").asInt()).param("selected", item.get("isSelected").asBoolean())
            .query(Long.class).single();
      } else {
        itemId = oldId;
        jdbc.sql("""
            UPDATE content_item SET kind=:kind,title=:title,body=:body,display_order=:position,is_selected=:selected,
              illustration_code=CASE WHEN :kind <> 'EXPERIENCE' THEN NULL
                                     WHEN :hasIllustration THEN :illustration ELSE illustration_code END
            WHERE id=:id AND revision_id=:revision
            """).param("revision", revision).param("id", itemId).param("kind", item.get("kind").asString())
            .param("hasIllustration", item.has("illustrationCode"))
            .param("illustration", illustration, java.sql.Types.VARCHAR)
            .param("title", nullable(item.get("title")), java.sql.Types.VARCHAR)
            .param("body", nullable(item.get("body")), java.sql.Types.VARCHAR)
            .param("position", item.get("displayOrder").asInt()).param("selected", item.get("isSelected").asBoolean()).update();
      }
      jdbc.sql("DELETE FROM content_source WHERE content_item_id=:id").param("id", itemId).update();
      // 출처 연결을 다시 만들 때 요청 값으로 검수자를 지정할 수 없도록 저장 전 조회한 기록만 사용함.
      HashMap<String, JsonNode> previous = new HashMap<>();
      if (unchanged) {
        for (JsonNode link : old.get("sources")) {
          previous.put(link.at("/sourceDocument/id").asString(), link);
        }
      }
      ArrayList<DraftSourceStore.Link> links = new ArrayList<>();
      for (JsonNode source : item.get("sources")) {
        String id = source.get("sourceDocumentId").asString();
        JsonNode oldSource = previous.get(id);
        boolean preserve = oldSource != null
            && oldSource.get("evidenceNote").equals(source.get("evidenceNote"))
            && !oldSource.get("checkedAt").isNull();
        links.add(new DraftSourceStore.Link(Long.parseLong(id), nullable(source.get("evidenceNote")), null,
            source.get("reviewAction").asString().equals("CONFIRM"),
            preserve ? oldSource.get("checkedAt").asString() : null,
            preserve ? Long.parseLong(oldSource.at("/checkedBy/id").asString()) : null));
      }
      sourceStore.insertContent(itemId, actorId, links);
    }
  }

  /**
   * 선택 항목의 JSON 값을 JDBC에 바인딩할 문자열로 변환함.
   *
   * @param value 문자열 또는 JSON null 노드
   * @return 문자열 값. JSON null은 Java의 {@code null}
   */
  private static String nullable(JsonNode value) { return value.isNull() ? null : value.asString(); }
  /**
   * 저장할 수 없는 참조를 요청 본문의 정확한 위치와 연결함.
   *
   * @param path 잘못된 값을 가리키는 요청 본문의 JSON Pointer
   * @param message 관리자에게 전달할 검증 실패 사유
   * @return 위반 경로와 메시지를 담은 422 검증 오류
   */
  private static ApiException invalid(String path, String message) {
    return ApiException.validation(path, message);
  }
}
