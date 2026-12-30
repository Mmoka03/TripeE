package com.tripee.backend.repository.admin;

import com.tripee.backend.common.exception.ApiException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 도시 초안의 생성부터 편집, 안전정보 재검토, 게시 및 폐기까지 리비전과 감사 이력을 관리함. */
@Repository
@Profile("postgres")
public class DraftRepository {
  private final JdbcClient jdbc;
  private final DraftSafetyStore safetyStore;
  private final DraftContentStore contents;
  private final DraftPublicationStore publications;
  private final ObjectMapper json;
  /** 저장 전후의 초안과 감사 이력을 동일한 구조로 조회할 때 사용하는 공통 SQL임. */
  private final String draftDetailSql;

  /**
   * 초안 전체 조회 SQL을 읽고 일반 콘텐츠와 안전정보의 편집·게시 처리를 연결함.
   *
   * @param jdbc 호출자의 트랜잭션에 참여하는 JDBC 클라이언트
   * @param json 조회한 JSON을 읽거나 감사 기록을 직렬화할 매퍼
   * @param safetyStore 안전정보 리비전과 검수 근거를 관리할 저장소
   * @param publications 게시본 전환과 게시 시점 이력을 담당할 저장소
   * @param contents 태그·사진·콘텐츠 연결을 교체할 저장소
   * @param sql 기본 정보와 연결된 항목을 하나의 JSON으로 구성할 SQL 리소스
   * @throws IOException 초안 상세 SQL을 읽을 수 없는 경우
   */
  public DraftRepository(JdbcClient jdbc, ObjectMapper json, DraftSafetyStore safetyStore,
      DraftPublicationStore publications, DraftContentStore contents,
      @Value("classpath:sql/draft-detail.sql") Resource sql) throws IOException {
    this.jdbc = jdbc;
    this.safetyStore = safetyStore;
    this.contents = contents;
    this.publications = publications;
    this.json = json;
    this.draftDetailSql = sql.getContentAsString(StandardCharsets.UTF_8);
  }

  /**
   * 도시가 현재 참조하는 초안의 편집 버전과 콘텐츠, 사진 및 안전정보를 함께 조회함.
   *
   * @param cityId 대상 도시 ID
   * @return 현재 초안의 전체 JSON. 도시 또는 연결된 초안이 없으면 빈 결과
   */
  public Optional<JsonNode> find(long cityId) {
    return jdbc.sql(draftDetailSql).param("cityId", cityId).query((row, n) -> json.readTree(row.getString("draft"))).optional();
  }

  /**
   * 기존 초안이 없고 게시본이 있을 때만 게시 내용을 새 리비전으로 복사하고 생성 이력을 기록함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @throws ApiException 이미 초안이 있거나 복사할 게시본이 없는 경우
   */
  public void create(long cityId, long actorId) {
    CityPointers city = findCityPointers(cityId);
    if (city.draft() != null) {
      throw new ApiException(HttpStatus.CONFLICT, "DRAFT_ALREADY_EXISTS", "이미 초안이 있습니다.");
    }
    if (city.published() == null) {
      throw new ApiException(HttpStatus.CONFLICT, "DRAFT_NOT_AVAILABLE", "복사할 공개본이 없습니다.");
    }

    // 도시에 초안을 연결하기 전에 게시본의 하위 항목까지 복사해 생성 이력에 완성된 편집 상태를 기록함.
    long draftRevisionId = insertDraftFromPublished(cityId, actorId, city);
    copyTagsAndPhotos(city.published(), draftRevisionId);
    copyContentWithSources(city.published(), draftRevisionId);
    jdbc.sql("UPDATE city SET draft_revision_id=:revision WHERE id=:cityId")
        .param("revision", draftRevisionId).param("cityId", cityId).update();
    recordDraftCreation(cityId, actorId, draftRevisionId);
  }

  /**
   * 초안 생성 가능 여부와 복사 기준을 판단할 도시의 게시본, 초안 및 안전정보 ID를 조회함.
   *
   * @param cityId 대상 도시 ID
   * @return 복사 대상과 검토 기준을 결정할 리비전별 ID
   */
  private CityPointers findCityPointers(long cityId) {
    return jdbc.sql("""
        SELECT published_revision_id, draft_revision_id, published_safety_revision_id
        FROM city WHERE id=:cityId
        """).param("cityId", cityId).query((r, n) -> new CityPointers(
            r.getObject("published_revision_id", Long.class), r.getObject("draft_revision_id", Long.class),
            r.getObject("published_safety_revision_id", Long.class))).single();
  }

  /**
   * 기존 리비전과 감사 이력에서 다음 번호를 정하고 현재 안전 게시본을 초안의 검토 기준으로 설정함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param city 복사할 게시본과 검토 기준 안전정보의 참조 값
   * @return 새로 생성한 초안의 리비전 ID
   */
  private long insertDraftFromPublished(long cityId, long actorId, CityPointers city) {
    // 폐기된 초안의 번호도 재사용하지 않도록 감사 이력과 현재 버전의 최댓값을 함께 확인함.
    return jdbc.sql("""
        INSERT INTO city_revision(city_id, revision_no, name_ko, name_en, latitude, longitude, tagline,
          base_safety_revision_id, created_by, updated_by)
        SELECT :cityId, GREATEST(COALESCE((SELECT max(revision_no) FROM city_revision WHERE city_id=:cityId),0),
          COALESCE((SELECT max((after_data->>'revisionNo')::integer) FROM audit_event
            WHERE city_ref_id=:cityId AND after_data->>'revisionNo' ~ '^[0-9]+$'),0)) + 1,
          name_ko, name_en, latitude, longitude, tagline, :safety, :actor, :actor
        FROM city_revision WHERE id=:published RETURNING id
        """).param("cityId", cityId).param("safety", city.safety(), Types.BIGINT)
        .param("actor", actorId).param("published", city.published()).query(Long.class).single();
  }

  /**
   * 게시본이 참조하는 태그와 사진을 표시 순서, 설명 및 초점 좌표와 함께 새 초안에 연결함.
   *
   * @param publishedRevisionId 복사할 일반 게시본의 리비전 ID
   * @param draftRevisionId 새로 생성한 일반 초안의 리비전 ID
   */
  private void copyTagsAndPhotos(long publishedRevisionId, long draftRevisionId) {
    jdbc.sql("""
        INSERT INTO revision_tag(revision_id, tag_id)
        SELECT :draft, tag_id FROM revision_tag WHERE revision_id=:published
        """).param("draft", draftRevisionId).param("published", publishedRevisionId).update();
    jdbc.sql("""
        INSERT INTO revision_photo(revision_id, photo_asset_id, display_order, alt_text, caption, focus_x, focus_y)
        SELECT :draft, photo_asset_id, display_order, alt_text, caption, focus_x, focus_y FROM revision_photo WHERE revision_id=:published
        """).param("draft", draftRevisionId).param("published", publishedRevisionId).update();
  }

  /**
   * 콘텐츠별로 새 ID를 발급하고 기존 출처의 근거와 검수 기록을 새 항목에 복사함.
   *
   * @param publishedRevisionId 복사할 일반 게시본의 리비전 ID
   * @param draftRevisionId 새로 생성한 일반 초안의 리비전 ID
   */
  private void copyContentWithSources(long publishedRevisionId, long draftRevisionId) {
    List<Long> sourceItemIds = jdbc.sql("SELECT id FROM content_item WHERE revision_id=:published ORDER BY id")
        .param("published", publishedRevisionId).query(Long.class).list();
    for (long sourceItemId : sourceItemIds) {
      long copiedItemId = jdbc.sql("""
          INSERT INTO content_item(revision_id, kind, title, body, display_order, is_selected, illustration_code)
          SELECT :revision, kind, title, body, display_order, is_selected, illustration_code FROM content_item WHERE id=:sourceItemId
          RETURNING id
          """).param("revision", draftRevisionId).param("sourceItemId", sourceItemId).query(Long.class).single();
      jdbc.sql("""
          INSERT INTO content_source(content_item_id, source_document_id, evidence_note, checked_at, checked_by)
          SELECT :copiedItemId, source_document_id, evidence_note, checked_at, checked_by
          FROM content_source WHERE content_item_id=:sourceItemId
          """).param("copiedItemId", copiedItemId).param("sourceItemId", sourceItemId).update();
    }
  }

  /**
   * 복사와 연결을 마친 초안을 다시 조회해 생성 시점의 감사 기록으로 저장함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param draftRevisionId 새로 생성한 일반 초안의 리비전 ID
   */
  private void recordDraftCreation(long cityId, long actorId, long draftRevisionId) {
    JsonNode snapshot = find(cityId).orElseThrow();
    jdbc.sql("""
        INSERT INTO audit_event(actor_id, city_ref_id, revision_ref_id, action, after_data)
        VALUES (:actor, :cityId, :revision, 'CREATE_DRAFT', CAST(:snapshot AS jsonb))
        """).param("actor", actorId).param("cityId", cityId).param("revision", draftRevisionId)
        .param("snapshot", json.writeValueAsString(snapshot)).update();
  }

  /**
   * 기존 안전 초안이 누락된 요청을 거절하고 내용 교체 후 편집 버전을 올려 변경 이력을 기록함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param before 변경 전 초안 전체와 검수 정보
   * @param input 서비스가 구조를 검증한 전체 초안 교체 요청
   * @throws ApiException 연결 정보가 잘못됐거나 기존 안전 초안을 누락했거나 안전정보 재검토가 필요한 경우
   */
  public void replace(long cityId, long actorId, JsonNode before, JsonNode input) {
    long revision = Long.parseLong(before.get("revisionId").asString());
    // 수정 중인 안전정보를 누락해 재검토 절차를 건너뛰는 요청을 차단함.
    if (input.get("safetyDraft").isNull() && !before.get("safetyDraft").isNull()) {
      throw new ApiException(HttpStatus.CONFLICT, "SAFETY_DRAFT_CANNOT_BE_DROPPED", "수정 중인 안전정보를 유지해 주세요.");
    }
    contents.replace(cityId, revision, actorId, before, input);
    if (!input.get("safetyDraft").isNull()) {
      try {
        safetyStore.replaceSafety(cityId, revision, actorId, input.get("safetyDraft"));
      } catch (ApiException ex) {
        throw ex.withPathPrefix("/safetyDraft");
      }
    }
    JsonNode coords = input.get("coordinates");
    jdbc.sql("""
        UPDATE city_revision SET name_ko=:ko,name_en=:en,tagline=:tagline,latitude=:latitude,longitude=:longitude,
          edit_version=edit_version+1,updated_at=CURRENT_TIMESTAMP,updated_by=:actor WHERE id=:revision
        """).param("ko", nullable(input.get("nameKo")), Types.VARCHAR)
        .param("en", nullable(input.get("nameEn")), Types.VARCHAR)
        .param("tagline", nullable(input.get("tagline")), Types.VARCHAR)
        .param("latitude", coords.isNull() ? null : coords.get("latitude").decimalValue(), Types.NUMERIC)
        .param("longitude", coords.isNull() ? null : coords.get("longitude").decimalValue(), Types.NUMERIC)
        .param("actor", actorId).param("revision", revision).update();
    recordDraftUpdate(cityId, actorId, revision, before);
  }

  /**
   * 도시의 일반 초안을 유지한 채 이전 안전정보를 기준으로 새 안전 게시본을 생성함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param previousRevision 직전 안전정보 리비전 ID. 비교할 버전이 없으면 {@code null}
   * @param input 검토 상태와 출처를 포함한 게시용 안전정보
   * @return 게시 시각과 게시자를 기록한 새 안전정보 리비전 ID
   * @throws ApiException 등록되지 않은 출처를 참조한 경우
   */
  public long createPublishedSafety(long cityId, long actorId, Long previousRevision, JsonNode input) {
    return safetyStore.createPublishedSafety(cityId, actorId, previousRevision, input);
  }

  /**
   * 국가 단위 안전정보의 이전 리비전과 새 게시본을 연결해 게시 ID를 반환함.
   *
   * @param countryId 전국 공지를 게시할 국가 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param previousRevision 직전 안전정보 리비전 ID. 비교할 버전이 없으면 {@code null}
   * @param input 검토 상태와 출처를 포함한 게시용 안전정보
   * @return 게시 시각과 게시자를 기록한 새 안전정보 리비전 ID
   * @throws ApiException 등록되지 않은 출처를 참조한 경우
   */
  public long createPublishedCountrySafety(long countryId, long actorId, Long previousRevision, JsonNode input) {
    return safetyStore.createPublishedCountrySafety(countryId, actorId, previousRevision, input);
  }

  /**
   * 도시 안전정보의 독립 게시 전후 내용을 작업자와 새 리비전 ID에 연결해 기록함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param safetyId 새로 게시한 안전정보 리비전 ID
   * @param before 독립 게시 직전의 공개 안전정보
   * @param after 새 버전으로 전환한 뒤 조회한 공개 안전정보
   */
  public void auditSafety(long cityId, long actorId, long safetyId, JsonNode before, JsonNode after) {
    safetyStore.auditSafety(cityId, actorId, safetyId, before, after);
  }

  /**
   * 재검토한 게시본을 기준으로 안전 초안을 갱신하고 일반 콘텐츠를 유지한 채 편집 버전과 이력을 갱신함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param before 변경 전 초안 전체와 검수 정보
   * @param safety 관리자가 최신 공개본과 대조해 재작성한 안전정보
   * @param reviewedId 재검토한 안전 게시본 ID. 게시 전 상태를 검토했다면 {@code null}
   * @throws ApiException 출처가 존재하지 않거나 검토 기준이 맞지 않는 경우
   */
  public void reviewSafety(long cityId, long actorId, JsonNode before, JsonNode safety, Long reviewedId) {
    long revision = Long.parseLong(before.get("revisionId").asString());
    // 재검토가 끝난 버전을 일반 초안과 연결된 안전 초안 양쪽의 새 기준으로 맞춤.
    jdbc.sql("UPDATE city_revision SET base_safety_revision_id=:base WHERE id=:revision")
        .param("base", reviewedId, Types.BIGINT).param("revision", revision).update();
    JsonNode existing = before.get("safetyDraft");
    if (!existing.isNull()) {
      jdbc.sql("UPDATE safety_revision SET base_revision_id=:base WHERE id=:id AND published_at IS NULL")
          .param("base", reviewedId, Types.BIGINT)
          .param("id", Long.parseLong(existing.get("revisionId").asString())).update();
    }
    try {
      safetyStore.replaceSafety(cityId, revision, actorId, safety);
    } catch (ApiException ex) {
      throw ex.withPathPrefix("/safety");
    }
    jdbc.sql("""
        UPDATE city_revision SET edit_version=edit_version+1,updated_at=CURRENT_TIMESTAMP,updated_by=:actor
        WHERE id=:revision
        """).param("actor", actorId).param("revision", revision).update();
    recordDraftUpdate(cityId, actorId, revision, before);
  }

  /**
   * 저장 결과를 다시 조회해 요청 전 초안과 함께 수정 이력에 기록함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param revisionId 편집 버전을 갱신한 일반 초안 ID
   * @param before 변경 전 초안 전체와 검수 정보
   */
  private void recordDraftUpdate(long cityId, long actorId, long revisionId, JsonNode before) {
    JsonNode after = find(cityId).orElseThrow();
    jdbc.sql("""
        INSERT INTO audit_event(actor_id, city_ref_id, revision_ref_id, action, before_data, after_data)
        VALUES (:actor, :city, :revision, 'UPDATE_DRAFT', CAST(:before AS jsonb), CAST(:after AS jsonb))
        """).param("actor", actorId).param("city", cityId).param("revision", revisionId)
        .param("before", json.writeValueAsString(before)).param("after", json.writeValueAsString(after)).update();
  }

  /**
   * 선택 항목의 JSON 값을 JDBC에 바인딩할 문자열로 변환함.
   *
   * @param value 문자열 또는 JSON null 노드
   * @return 문자열 값. JSON null은 Java의 {@code null}
   */
  private static String nullable(JsonNode value) {
    return value.isNull() ? null : value.asString();
  }

  /**
   * 게시본이 없는 준비 중 도시의 초안 폐기를 거부하고 나머지는 이력을 남긴 뒤 연결된 안전 초안과 함께 삭제함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param before 변경 전 초안 전체와 검수 정보
   * @throws ApiException 일반 게시본이 없는 준비 중 도시에서 초안을 폐기하려는 경우
   */
  public void discard(long cityId, long actorId, JsonNode before) {
    long revision = Long.parseLong(before.get("revisionId").asString());
    DiscardState pointers = jdbc.sql("SELECT visibility, published_revision_id FROM city WHERE id=:id")
        .param("id", cityId).query((r, n) -> new DiscardState(
            r.getString("visibility"), r.getObject("published_revision_id", Long.class))).single();
    if ("PREPARING".equals(pointers.visibility()) && pointers.published() == null) {
      throw new ApiException(HttpStatus.CONFLICT, "PREPARING_REQUIRES_REVISION", "먼저 도시를 비공개로 전환해 주세요.");
    }
    jdbc.sql("""
        INSERT INTO audit_event(actor_id, city_ref_id, revision_ref_id, action, before_data)
        VALUES (:actor, :cityId, :revision, 'DISCARD_DRAFT', CAST(:snapshot AS jsonb))
        """).param("actor", actorId).param("cityId", cityId).param("revision", revision)
        .param("snapshot", json.writeValueAsString(before)).update();
    Long safety = jdbc.sql("SELECT draft_safety_revision_id FROM city_revision WHERE id=:revision")
        .param("revision", revision).query((r, n) -> new SafetyReference(r.getObject(1, Long.class)))
        .single().id();
    // 도시에서 일반 초안으로, 일반 초안에서 안전 초안으로 이어지는 참조 순서대로 해제함.
    jdbc.sql("UPDATE city SET draft_revision_id=NULL WHERE id=:cityId").param("cityId", cityId).update();
    jdbc.sql("DELETE FROM city_revision WHERE id=:revision").param("revision", revision).update();
    if (safety != null) {
      jdbc.sql("DELETE FROM safety_revision WHERE id=:id").param("id", safety).update();
    }
  }

  /**
   * 도시 초안과 적용할 안전정보를 게시 처리에 전달하고 확정한 도시 리비전 ID를 반환함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param draft 게시 검증을 마친 일반 초안과 연결된 안전 초안
   * @param effectiveSafety 일반 게시 시 적용할 안전정보. 안전 초안이 없으면 현재 안전 게시본을 사용함
   * @return 새 일반 게시본의 리비전 ID
   * @throws IllegalStateException 게시 결과를 감사 이력 한 건으로 기록하지 못한 경우
   */
  public long publish(long cityId, long actorId, JsonNode draft, JsonNode effectiveSafety) {
    return publications.publish(cityId, actorId, draft, effectiveSafety);
  }

  /**
   * 새 초안 생성에 필요한 도시의 일반 게시본과 초안, 안전 게시본 참조를 묶어 전달함.
   *
   * @param published 기존 일반 게시본의 리비전 ID. 최초 게시 전에는 {@code null}
   * @param draft 이미 작업 중인 일반 초안 ID. 없으면 {@code null}
   * @param safety 현재 공개 안전정보 ID. 게시본이 없으면 {@code null}
   */
  private record CityPointers(Long published, Long draft, Long safety) {}
  /**
   * 초안 폐기 후에도 준비 중인 도시를 표시할 수 있는지 판단할 상태와 게시본 ID를 보관함.
   *
   * @param visibility 폐기 전 도시의 공개 상태
   * @param published 기존 일반 게시본의 리비전 ID. 최초 게시 전에는 {@code null}
   */
  private record DiscardState(String visibility, Long published) {}
  /**
   * 연결된 안전 초안이 없어 ID가 비어 있는 경우까지 조회 결과로 표현함.
   *
   * @param id 폐기할 초안의 안전 리비전 ID. 안전정보를 수정하지 않았으면 {@code null}
   */
  private record SafetyReference(Long id) {}
}
