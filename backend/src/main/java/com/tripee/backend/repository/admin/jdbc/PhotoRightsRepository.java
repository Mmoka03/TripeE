package com.tripee.backend.repository.admin.jdbc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 도시별 사진의 권리 검수, 공개 차단 및 해제, 증빙 보존과 변경 이력 기록을 담당함. */
@Repository
@Profile("postgres")
public class PhotoRightsRepository {
  private final JdbcClient jdbc;
  private final ObjectMapper json;

  public PhotoRightsRepository(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /** 권리 정보와 버전, 현재 공개 여부, 원본 보유 및 같은 도시 내 중복 여부를 전달함. */
  public record Asset(String id, String cityId, String imageUrl, String largeImageUrl,
                      String sourceKind, String workTitle, String sourceUrl, String creatorName,
                      String licenseName, String licenseUrl, String usageNote, Instant rightsCheckedAt,
                      Instant blockedAt, String rightsVersion, boolean publiclyVisible,
                      boolean hasOriginal, boolean duplicate) {}
  /** 검수 당시 권리 정보와 검수자, 첨부 여부 및 공개 종료 후 보존 상태를 전달함. */
  public record Evidence(String id, String checkedBy, Instant checkedAt, JsonNode rightsSnapshot,
                         boolean hasFile, Instant lastPublicEndAt, boolean retentionHold) {}

  private static final String SELECT = """
      select a.id,a.city_id,a.source_kind,a.work_title,a.source_url,a.creator_name,a.license_name,
             a.license_url,a.usage_note,a.rights_checked_at,a.blocked_at,a.rights_version,
             a.original_key is not null as has_original,
             a.blocked_at is null and a.rights_checked_at is not null and c.visibility='PUBLIC'
               and exists (select 1 from revision_photo p where p.revision_id=c.published_revision_id
                           and p.photo_asset_id=a.id) as publicly_visible,
             exists (select 1 from photo_asset b where b.city_id=a.city_id and b.id<>a.id
                     and b.original_sha256=a.original_sha256) as duplicate
      from photo_asset a join city c on c.id=a.city_id where a.city_id=:city
      """;

  private static Instant instant(ResultSet rs, String name) throws SQLException {
    Timestamp timestamp = rs.getTimestamp(name);
    return timestamp == null ? null : timestamp.toInstant();
  }

  /** 사진 ID로 두 크기의 미디어 URL을 만들고 권리 정보와 조회 시점의 공개 상태를 구성함. */
  private static Asset asset(ResultSet rs, int row) throws SQLException {
    String id = rs.getString("id");
    String url = "/api/v1/media/photo-assets/" + id;
    return new Asset(id, rs.getString("city_id"), url, url + "/large", rs.getString("source_kind"),
        rs.getString("work_title"), rs.getString("source_url"), rs.getString("creator_name"),
        rs.getString("license_name"), rs.getString("license_url"), rs.getString("usage_note"),
        instant(rs, "rights_checked_at"), instant(rs, "blocked_at"), rs.getString("rights_version"),
        rs.getBoolean("publicly_visible"), rs.getBoolean("has_original"), rs.getBoolean("duplicate"));
  }

  /** 도시에 등록된 모든 사진에 대해 권리 상태와 공개 여부를 ID 순으로 조회함. */
  public List<Asset> list(long city) {
    return jdbc.sql(SELECT + " order by a.id").param("city", city).query(PhotoRightsRepository::asset).list();
  }

  /** 도시와 사진 ID가 모두 일치할 때만 해당 사진의 권리 정보와 버전을 반환함. */
  public Optional<Asset> find(long city, long photo) {
    return jdbc.sql(SELECT + " and a.id=:photo").param("city", city).param("photo", photo)
        .query(PhotoRightsRepository::asset).optional();
  }

  /** 도시와 사진 순으로 행을 잠그며 삭제 후에도 남는 증빙을 처리할 수 있도록 행이 없어도 잠금 절차를 계속함. */
  public void lock(long city, long photo) {
    jdbc.sql("select id from city where id=? for update").param(city).query(Long.class).optional();
    jdbc.sql("select id from photo_asset where city_id=? and id=? for update")
        .params(city, photo).query(Long.class).optional();
  }

  /** 사진 삭제 후에도 보류와 만료 처리가 같은 순서를 따르도록 도시와 사진의 잠금 절차를 거쳐 증빙을 ID순으로 잠금. */
  public void lockEvidence(long city, long photo) {
    lock(city, photo);
    jdbc.sql("select id from photo_rights_evidence where city_ref_id=? and photo_ref_id=? order by id for update")
        .params(city, photo).query(Long.class).list();
  }

  /** 표시용 파일과 원본의 저장 키, 원본 해시 및 검수한 권리 정보를 등록하고 사진 ID를 반환함. */
  public long register(long city, String panel, String large, String original, String sha, JsonNode rights) {
    return jdbc.sql("""
        insert into photo_asset(city_id,storage_key,large_key,original_key,original_sha256,
          source_kind,work_title,source_url,creator_name,license_name,license_url,usage_note,rights_checked_at)
        select ?,?,?,?,?,r."sourceKind",r."workTitle",r."sourceUrl",r."creatorName",
               r."licenseName",r."licenseUrl",r."usageNote",now()
        from jsonb_to_record(cast(? as jsonb)) as r("sourceKind" text,"workTitle" text,"sourceUrl" text,
          "creatorName" text,"licenseName" text,"licenseUrl" text,"usageNote" text)
        returning id
        """).params(city, panel, large, original, sha, rights.toString()).query(Long.class).single();
  }

  /** 차단 상태를 유지한 채 권리 버전을 1 올리고 재검수한 권리 정보와 확인 시각을 저장함. */
  public void review(long city, long photo, JsonNode rights) {
    jdbc.sql("""
        update photo_asset set source_kind=r."sourceKind",work_title=r."workTitle",source_url=r."sourceUrl",
          creator_name=r."creatorName",license_name=r."licenseName",license_url=r."licenseUrl",
          usage_note=r."usageNote",rights_checked_at=now(),rights_version=rights_version+1
        from jsonb_to_record(cast(? as jsonb)) as r("sourceKind" text,"workTitle" text,"sourceUrl" text,
          "creatorName" text,"licenseName" text,"licenseUrl" text,"usageNote" text)
        where city_id=? and id=?
        """).params(rights.toString(), city, photo).update();
  }

  /** 검수 시각과 차단 상태는 유지하고 작가명을 정정한 뒤 권리 버전을 갱신함. */
  public void correct(long city, long photo, String creator) {
    jdbc.sql("update photo_asset set creator_name=?, rights_version=rights_version+1 where city_id=? and id=?")
        .params(creator, city, photo).update();
  }

  /** 차단 시각을 기록하고 기존 검수 시각을 비워 재검수가 필요하도록 권리 상태와 버전을 변경함. */
  public void block(long city, long photo) {
    jdbc.sql("""
        update photo_asset set blocked_at=now(),rights_checked_at=null,rights_version=rights_version+1
        where city_id=? and id=?
        """).params(city, photo).update();
  }

  /** 기존 검수 기록을 유지한 채 차단 시각을 지우고 권리 버전을 갱신함. */
  public void release(long city, long photo) {
    jdbc.sql("update photo_asset set blocked_at=null,rights_version=rights_version+1 where city_id=? and id=?")
        .params(city, photo).update();
  }

  /** 사진 권리 변경 전후 데이터를 작업자와 도시 및 작업 종류에 연결해 감사 이력에 저장함. */
  public void audit(long actor, long city, String action, JsonNode before, JsonNode after) {
    jdbc.sql("""
        insert into audit_event(actor_id,city_ref_id,action,before_data,after_data)
        values(?,?,?,cast(? as jsonb),cast(? as jsonb))
        """).params(actor, city, action, before.toString(), after.toString()).update();
  }

  /** 현재 검수 시각과 작업자를 새 증빙에 기록하고 기존 증빙 중 하나라도 보존 보류 상태이면 이를 승계함. */
  public void recordEvidence(long city, long photo, long actor, JsonNode snapshot, String key) {
    jdbc.sql("""
        insert into photo_rights_evidence(city_ref_id,photo_ref_id,checked_by,checked_at,rights_snapshot,
                                          evidence_key,retention_hold)
        select a.city_id,a.id,:actor,a.rights_checked_at,cast(:snapshot as jsonb),:key,
          exists(select 1 from photo_rights_evidence e where e.city_ref_id=a.city_id
                 and e.photo_ref_id=a.id and e.retention_hold)
        from photo_asset a where a.city_id=:city and a.id=:photo
        """).param("city", city).param("photo", photo).param("actor", actor)
        .param("snapshot", snapshot.toString()).param("key", key).update();
  }

  /** 사진이 삭제된 후에도 도시와 사진 참조 ID로 증빙을 최신 검수 순으로 조회함. */
  public List<Evidence> evidence(long city, long photo) {
    return jdbc.sql("""
        select id,checked_by,checked_at,rights_snapshot,evidence_key is not null as has_file,
               last_public_end_at,retention_hold
        from photo_rights_evidence where city_ref_id=? and photo_ref_id=? order by checked_at desc,id desc
        """).params(city, photo).query((rs, row) -> new Evidence(rs.getString("id"), rs.getString("checked_by"),
            instant(rs, "checked_at"), json.readTree(rs.getString("rights_snapshot")), rs.getBoolean("has_file"),
            instant(rs, "last_public_end_at"), rs.getBoolean("retention_hold"))).list();
  }

  /** 한 사진의 모든 증빙에 동일한 보존 보류 상태를 적용하고 갱신된 행 수를 반환함. */
  public int hold(long city, long photo, boolean hold) {
    return jdbc.sql("""
        update photo_rights_evidence set retention_hold=? where city_ref_id=? and photo_ref_id=?
        """).params(hold, city, photo).update();
  }

  /** 해당 도시의 사진에 원본 파일이 등록된 경우에만 원본 저장 키를 반환함. */
  public Optional<String> originalKey(long city, long photo) {
    return jdbc.sql("select original_key from photo_asset where city_id=? and id=? and original_key is not null")
        .params(city, photo).query(String.class).optional();
  }

  /** 도시와 사진의 참조 ID 및 증빙 ID가 일치하고 첨부 파일이 있을 때만 저장 키를 조회함. */
  public Optional<String> evidenceKey(long city, long photo, long evidence) {
    return jdbc.sql("""
        select evidence_key from photo_rights_evidence
        where city_ref_id=? and photo_ref_id=? and id=? and evidence_key is not null
        """).params(city, photo, evidence).query(String.class).optional();
  }
}
