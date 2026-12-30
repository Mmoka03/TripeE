package com.tripee.backend.repository.admin;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 게시본 전환과 감사 기록은 호출자의 도시 잠금 트랜잭션에 참여함. */
@Repository
@Profile("postgres")
class DraftPublicationStore {
  private final JdbcClient jdbc;
  private final ObjectMapper json;
  private final SafetyRepository safety;

  /**
   * 일반 게시를 확정한 뒤 안전정보를 다시 조회해 게시 시점의 이력을 남기도록 구성함.
   *
   * @param jdbc 호출자의 트랜잭션에 참여하는 JDBC 클라이언트
   * @param json 조회한 JSON을 읽거나 감사 기록을 직렬화할 매퍼
   * @param safety 게시 당시의 안전정보와 게시자를 조회할 저장소
   */
  DraftPublicationStore(JdbcClient jdbc, ObjectMapper json, SafetyRepository safety) {
    this.safety = safety;
    this.jdbc = jdbc;
    this.json = json;
  }

  /**
   * 검토한 안전 초안이 있으면 함께 게시하고, 없으면 현재 안전 게시본을 유지함. 둘 다 없으면 미검증 버전을 생성함.
   * 나중에 독립 게시로 안전정보가 달라져도 게시 당시 내용을 조회할 수 있도록 확정된 버전을 이력에 남긴 뒤 편집권을 해제함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param draft 게시 검증을 마친 일반 초안과 연결된 안전 초안
   * @param effectiveSafety 일반 게시 시 적용할 안전정보. 안전 초안이 없으면 현재 안전 게시본을 사용함
   * @return 새 일반 게시본의 리비전 ID
   * @throws IllegalStateException 게시 결과를 감사 이력 한 건으로 기록하지 못한 경우
   * @see "docs/backend/api-v1.md §5 관리자 API 목록"
   */
  long publish(long cityId, long actorId, JsonNode draft, JsonNode effectiveSafety) {
    long revision = Long.parseLong(draft.get("revisionId").asString());
    // 일반 본문만 수정한 경우에는 초안 작성 중 독립 게시된 최신 안전정보를 그대로 연결함.
    Long safetyId;
    if (!draft.get("safetyDraft").isNull()) {
      safetyId = Long.parseLong(draft.get("safetyDraft").get("revisionId").asString());
      jdbc.sql("""
          UPDATE safety_revision SET published_at=CURRENT_TIMESTAMP,published_by=:actor
          WHERE id=:id AND city_id=:city AND published_at IS NULL
          """).param("actor", actorId).param("id", safetyId).param("city", cityId).update();
    } else if (!effectiveSafety.get("revisionId").isNull()) {
      safetyId = Long.parseLong(effectiveSafety.get("revisionId").asString());
    } else {
      safetyId = jdbc.sql("""
          INSERT INTO safety_revision(city_id,review_state,created_by,published_by,published_at)
          VALUES (:city,'UNVERIFIED',:actor,:actor,CURRENT_TIMESTAMP) RETURNING id
          """).param("city", cityId).param("actor", actorId).query(Long.class).single();
    }
    jdbc.sql("""
        UPDATE city_revision SET draft_safety_revision_id=NULL,safety_revision_at_publish_id=:safety,
          published_at=CURRENT_TIMESTAMP,published_by=:actor
        WHERE id=:revision AND city_id=:city AND published_at IS NULL
        """).param("safety", safetyId).param("actor", actorId).param("revision", revision).param("city", cityId).update();
    jdbc.sql("""
        UPDATE city SET visibility='PUBLIC',published_revision_id=:revision,draft_revision_id=NULL,
          published_safety_revision_id=:safety WHERE id=:city
        """).param("revision", revision).param("safety", safetyId).param("city", cityId).update();
    // 최초 게시와 동시 수정의 버전 ID·게시자는 포인터 전환 후에 확정된다.
    JsonNode publishedSafety = safety.current(cityId).orElseThrow();
    int recorded = jdbc.sql("""
        INSERT INTO audit_event(actor_id,city_ref_id,revision_ref_id,safety_revision_ref_id,
                                action,snapshot_schema_version,after_data)
        SELECT :actor,c.id,:revision,c.published_safety_revision_id,'PUBLISH',2,
          jsonb_build_object('schemaVersion',2,'draft',CAST(:draft AS jsonb),'safety',CAST(:safetyView AS jsonb),
            'country',jsonb_build_object('id',k.id::text,'code',k.code,'nameKo',k.name_ko,'nameEn',k.name_en),
            'tags',COALESCE((SELECT jsonb_agg(jsonb_build_object('id',t.id::text,'code',t.code,
                       'labelKo',t.label_ko,'labelEn',t.label_en) ORDER BY t.id)
              FROM revision_tag rt JOIN tag t ON t.id=rt.tag_id WHERE rt.revision_id=:revision),'[]'::jsonb))
        FROM city c JOIN country k ON k.id=c.country_id
        WHERE c.id=:city AND c.published_revision_id=:revision AND c.published_safety_revision_id=:safety
        """).param("actor", actorId).param("city", cityId).param("revision", revision)
        .param("safety", safetyId).param("draft", json.writeValueAsString(draft))
        .param("safetyView", json.writeValueAsString(publishedSafety)).update();
    // 도시와 안전정보의 게시 버전이 이력과 정확히 대응하지 않으면 편집권 해제 전에 전체 게시를 롤백함.
    if (recorded != 1) throw new IllegalStateException("게시 이력을 기록하지 못했습니다.");
    jdbc.sql("DELETE FROM city_edit_lock WHERE city_id=:city").param("city", cityId).update();
    return revision;
  }

}
