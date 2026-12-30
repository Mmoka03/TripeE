package com.tripee.backend.repository.admin.jdbc;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.CityModels.City;
import com.tripee.backend.repository.admin.AdminCityRepository.CreatedCityIds;
import java.math.BigDecimal;
import java.sql.Types;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

/** 도시 생성·삭제의 지연 제약조건과 감사 스냅샷 SQL을 관리함. */
@Repository
@Profile("postgres")
public class JdbcAdminCityCommands {
  private final JdbcClient jdbc;
  private final ObjectMapper json;

  /**
   * 도시 변경과 감사 기록에 같은 트랜잭션을 사용하도록 구성함.
   *
   * @param jdbc 호출자의 트랜잭션에 참여하는 JDBC 클라이언트
   * @param json 변경 전후의 도시 정보를 감사 기록용 JSON으로 변환할 매퍼
   */
  public JdbcAdminCityCommands(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /**
   * 국가 존재 여부를 확인하고 도시와 첫 리비전을 연결한 뒤 초안 생성 이력을 기록함.
   *
   * @param countryId 도시가 속할 국가 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param nameKo 한국어 도시명. 미입력 시 {@code null}
   * @param nameEn 영어 도시명. 미입력 시 {@code null}
   * @param tagline 도시 한 줄 소개. 미입력 시 {@code null}
   * @param latitude 도 단위 위도. 위치 미입력 시 {@code null}
   * @param longitude 도 단위 경도. 위치 미입력 시 {@code null}
   * @return 새 비공개 도시 ID와 이 도시에 연결한 첫 초안 ID
   * @throws ApiException 지정한 국가가 등록되어 있지 않은 경우
   */
  public CreatedCityIds create(
      long countryId, long actorId, String nameKo, String nameEn, String tagline,
      BigDecimal latitude, BigDecimal longitude) {
    boolean countryExists = jdbc.sql("SELECT EXISTS(SELECT 1 FROM country WHERE id = :id)")
        .param("id", countryId).query(Boolean.class).single();
    if (!countryExists) {
      throw ApiException.validation("/countryId", "국가를 확인해 주세요.");
    }
    // 도시 ID를 먼저 발급하고 초안 ID가 정해지면 도시의 초안 참조를 채움.
    long cityId = jdbc.sql("INSERT INTO city(country_id) VALUES (:countryId) RETURNING id")
        .param("countryId", countryId).query(Long.class).single();
    long revisionId = jdbc.sql("""
        INSERT INTO city_revision(city_id, revision_no, name_ko, name_en, latitude, longitude, tagline,
                                  created_by, updated_by)
        VALUES (:cityId, 1, :nameKo, :nameEn, :latitude, :longitude, :tagline, :actorId, :actorId)
        RETURNING id
        """).param("cityId", cityId).param("nameKo", nameKo, Types.VARCHAR)
        .param("nameEn", nameEn, Types.VARCHAR).param("latitude", latitude, Types.NUMERIC)
        .param("longitude", longitude, Types.NUMERIC).param("tagline", tagline, Types.VARCHAR)
        .param("actorId", actorId).query(Long.class).single();
    jdbc.sql("UPDATE city SET draft_revision_id = :revisionId WHERE id = :cityId")
        .param("revisionId", revisionId).param("cityId", cityId).update();
    jdbc.sql("""
        INSERT INTO audit_event(actor_id, city_ref_id, revision_ref_id, action, after_data)
        VALUES (:actorId, :cityId, :revisionId, 'CREATE_DRAFT',
                jsonb_build_object('cityId', CAST(:cityId AS text),
                  'countryId', CAST(:countryId AS text), 'revisionId', CAST(:revisionId AS text),
                  'nameKo', CAST(:nameKo AS text), 'nameEn', CAST(:nameEn AS text),
                  'latitude', CAST(:latitude AS numeric), 'longitude', CAST(:longitude AS numeric),
                  'tagline', CAST(:tagline AS text)))
        """).param("actorId", actorId).param("cityId", cityId).param("revisionId", revisionId)
        .param("countryId", countryId).param("nameKo", nameKo, Types.VARCHAR)
        .param("nameEn", nameEn, Types.VARCHAR).param("latitude", latitude, Types.NUMERIC)
        .param("longitude", longitude, Types.NUMERIC).param("tagline", tagline, Types.VARCHAR).update();
    return new CreatedCityIds(cityId, revisionId);
  }

  /**
   * 현재 게시본과 초안 참조를 유지한 채 도시의 공개 상태만 갱신함.
   *
   * @param cityId 대상 도시 ID
   * @param visibility 전환할 비공개 또는 준비 중 상태
   */
  public void setVisibility(long cityId, String visibility) {
    jdbc.sql("UPDATE city SET visibility=:visibility WHERE id=:id")
        .param("visibility", visibility).param("id", cityId).update();
  }

  /**
   * 공개에서 비공개로 바뀐 경우에만 UNPUBLISH로 구분해 변경 전후 도시 정보를 기록함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param before 상태가 바뀌기 직전의 도시 정보
   * @param after 변경 후 다시 조회한 도시 정보
   */
  public void recordVisibility(long cityId, long actorId, City before, City after) {
    jdbc.sql("""
        INSERT INTO audit_event(actor_id, city_ref_id, action, before_data, after_data)
        VALUES (:actor,:city,:action,CAST(:before AS jsonb),CAST(:after AS jsonb))
        """).param("actor", actorId).param("city", cityId)
        .param("action", "PUBLIC".equals(before.visibility()) && "HIDDEN".equals(after.visibility())
            ? "UNPUBLISH" : "SET_VISIBILITY")
        .param("before", json.writeValueAsString(before)).param("after", json.writeValueAsString(after)).update();
  }

  /**
   * 삭제 전 리비전과 연결 정보를 감사 이력에 남기고 사진 파일 정리를 예약한 뒤 참조를 해제하고 도시를 삭제함.
   *
   * @param cityId 잠금과 버전 확인을 마친 삭제 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   */
  public void delete(long cityId, long actorId) {
    // 파일 시스템은 DB 롤백으로 복구할 수 없어 삭제 작업은 예약만 하고 실제 파일 처리는 커밋 후에 맡김.
    // 삭제 후에는 원래 행에서 조회할 수 없으므로 출처와 연결 관계를 보존하고 사진 파일 키는 제외함.
    String snapshot = jdbc.sql("""
        SELECT jsonb_build_object('city',to_jsonb(c),'country',to_jsonb(k),
          'revisions',COALESCE((SELECT jsonb_agg(to_jsonb(r) ORDER BY r.id) FROM city_revision r WHERE r.city_id=c.id),'[]'),
          'safetyRevisions',COALESCE((SELECT jsonb_agg(to_jsonb(s) ORDER BY s.id) FROM safety_revision s WHERE s.city_id=c.id),'[]'),
          'tags',COALESCE((SELECT jsonb_agg(jsonb_build_object('revisionId',rt.revision_id::text,'tag',to_jsonb(t)))
            FROM revision_tag rt JOIN city_revision r ON r.id=rt.revision_id JOIN tag t ON t.id=rt.tag_id
            WHERE r.city_id=c.id),'[]'),
          'photos',COALESCE((SELECT jsonb_agg(jsonb_build_object(
            'id',a.id,'city_id',a.city_id,'source_url',a.source_url,'creator_name',a.creator_name,
            'license_name',a.license_name,'license_url',a.license_url,'work_title',a.work_title,
            'rights_checked_at',a.rights_checked_at,'blocked_at',a.blocked_at) ORDER BY a.id)
            FROM photo_asset a WHERE a.city_id=c.id),'[]'),
          'photoLinks',COALESCE((SELECT jsonb_agg(to_jsonb(p)) FROM revision_photo p
            JOIN city_revision r ON r.id=p.revision_id WHERE r.city_id=c.id),'[]'),
          'contentItems',COALESCE((SELECT jsonb_agg(to_jsonb(i)) FROM content_item i
            JOIN city_revision r ON r.id=i.revision_id WHERE r.city_id=c.id),'[]'),
          'contentSources',COALESCE((SELECT jsonb_agg(jsonb_build_object('link',to_jsonb(cs),'source',to_jsonb(sd)))
            FROM content_source cs JOIN content_item i ON i.id=cs.content_item_id
            JOIN city_revision r ON r.id=i.revision_id JOIN source_document sd ON sd.id=cs.source_document_id
            WHERE r.city_id=c.id),'[]'),
          'safetyItems',COALESCE((SELECT jsonb_agg(to_jsonb(i)) FROM safety_item i
            JOIN safety_revision r ON r.id=i.safety_revision_id WHERE r.city_id=c.id),'[]'),
          'safetySources',COALESCE((SELECT jsonb_agg(jsonb_build_object('link',to_jsonb(ss),'source',to_jsonb(sd)))
            FROM safety_source ss JOIN safety_item i ON i.id=ss.safety_item_id
            JOIN safety_revision r ON r.id=i.safety_revision_id JOIN source_document sd ON sd.id=ss.source_document_id
            WHERE r.city_id=c.id),'[]'))::text
        FROM city c JOIN country k ON k.id=c.country_id WHERE c.id=:id
        """).param("id", cityId).query(String.class).single();
    jdbc.sql("""
        INSERT INTO audit_event(actor_id,city_ref_id,action,before_data)
        VALUES (:actor,:city,'DELETE',CAST(:snapshot AS jsonb))
        """).param("actor", actorId).param("city", cityId).param("snapshot", snapshot).update();
    jdbc.sql("""
        INSERT INTO photo_cleanup_job(storage_key)
        SELECT files.key FROM photo_asset a
        CROSS JOIN LATERAL unnest(ARRAY[a.storage_key, a.large_key, a.original_key]) files(key)
        WHERE a.city_id=:city AND files.key IS NOT NULL ON CONFLICT DO NOTHING
        """).param("city", cityId).update();
    jdbc.sql("""
        UPDATE city SET visibility='HIDDEN',published_revision_id=NULL,draft_revision_id=NULL,
          published_safety_revision_id=NULL WHERE id=:city
        """).param("city", cityId).update();
    jdbc.sql("DELETE FROM city_revision WHERE city_id=:city").param("city", cityId).update();
    jdbc.sql("DELETE FROM safety_revision WHERE city_id=:city").param("city", cityId).update();
    jdbc.sql("DELETE FROM photo_asset WHERE city_id=:city").param("city", cityId).update();
    jdbc.sql("DELETE FROM city WHERE id=:city").param("city", cityId).update();
  }
}
