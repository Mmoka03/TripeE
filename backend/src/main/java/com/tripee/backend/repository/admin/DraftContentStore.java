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

  DraftContentStore(JdbcClient jdbc, DraftSourceStore sourceStore) {
    this.jdbc = jdbc;
    this.sourceStore = sourceStore;
  }

  /** 태그와 사진 소속, 출처를 확인하고 순서 교환 중 중복을 허용하도록 표시 순서의 유일성 검사를 지연함. */
  void replace(long cityId, long revision, long actorId, JsonNode before, JsonNode input) {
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
    jdbc.sql("SET CONSTRAINTS tripee.uq_content_order, tripee.uq_revision_photo_order DEFERRED").update();
    jdbc.sql("DELETE FROM revision_tag WHERE revision_id=:revision").param("revision", revision).update();
    for (JsonNode tag : input.get("tagIds")) {
      jdbc.sql("INSERT INTO revision_tag(revision_id,tag_id) VALUES (:revision,:tag)")
          .param("revision", revision).param("tag", Long.parseLong(tag.asString())).update();
    }
    jdbc.sql("DELETE FROM revision_photo WHERE revision_id=:revision").param("revision", revision).update();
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

  private static String nullable(JsonNode value) { return value.isNull() ? null : value.asString(); }
  private static ApiException invalid(String path, String message) {
    return ApiException.validation(path, message);
  }
}
