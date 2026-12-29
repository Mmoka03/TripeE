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

@Repository
@Profile("postgres")
public class PhotoRightsRepository {
  private final JdbcClient jdbc;
  private final ObjectMapper json;

  public PhotoRightsRepository(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  public record Asset(String id, String cityId, String imageUrl, String largeImageUrl,
                      String sourceKind, String workTitle, String sourceUrl, String creatorName,
                      String licenseName, String licenseUrl, String usageNote, Instant rightsCheckedAt,
                      Instant blockedAt, String rightsVersion, boolean publiclyVisible,
                      boolean hasOriginal, boolean duplicate) {}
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

  private static Asset asset(ResultSet rs, int row) throws SQLException {
    String id = rs.getString("id");
    String url = "/api/v1/media/photo-assets/" + id;
    return new Asset(id, rs.getString("city_id"), url, url + "/large", rs.getString("source_kind"),
        rs.getString("work_title"), rs.getString("source_url"), rs.getString("creator_name"),
        rs.getString("license_name"), rs.getString("license_url"), rs.getString("usage_note"),
        instant(rs, "rights_checked_at"), instant(rs, "blocked_at"), rs.getString("rights_version"),
        rs.getBoolean("publicly_visible"), rs.getBoolean("has_original"), rs.getBoolean("duplicate"));
  }

  public List<Asset> list(long city) {
    return jdbc.sql(SELECT + " order by a.id").param("city", city).query(PhotoRightsRepository::asset).list();
  }

  public Optional<Asset> find(long city, long photo) {
    return jdbc.sql(SELECT + " and a.id=:photo").param("city", city).param("photo", photo)
        .query(PhotoRightsRepository::asset).optional();
  }

  // 도시 삭제 후에도 남는 증빙을 위해 행이 없어도 잠금 절차는 계속함.
  public void lock(long city, long photo) {
    jdbc.sql("select id from city where id=? for update").param(city).query(Long.class).optional();
    jdbc.sql("select id from photo_asset where city_id=? and id=? for update")
        .params(city, photo).query(Long.class).optional();
  }

  // 사진이 삭제된 뒤에도 보류 요청과 만료 처리가 같은 순서로 증빙을 잠금.
  public void lockEvidence(long city, long photo) {
    lock(city, photo);
    jdbc.sql("select id from photo_rights_evidence where city_ref_id=? and photo_ref_id=? order by id for update")
        .params(city, photo).query(Long.class).list();
  }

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

  public void correct(long city, long photo, String creator) {
    jdbc.sql("update photo_asset set creator_name=?, rights_version=rights_version+1 where city_id=? and id=?")
        .params(creator, city, photo).update();
  }

  public void block(long city, long photo) {
    jdbc.sql("""
        update photo_asset set blocked_at=now(),rights_checked_at=null,rights_version=rights_version+1
        where city_id=? and id=?
        """).params(city, photo).update();
  }

  public void release(long city, long photo) {
    jdbc.sql("update photo_asset set blocked_at=null,rights_version=rights_version+1 where city_id=? and id=?")
        .params(city, photo).update();
  }

  public void audit(long actor, long city, String action, JsonNode before, JsonNode after) {
    jdbc.sql("""
        insert into audit_event(actor_id,city_ref_id,action,before_data,after_data)
        values(?,?,?,cast(? as jsonb),cast(? as jsonb))
        """).params(actor, city, action, before.toString(), after.toString()).update();
  }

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

  public List<Evidence> evidence(long city, long photo) {
    return jdbc.sql("""
        select id,checked_by,checked_at,rights_snapshot,evidence_key is not null as has_file,
               last_public_end_at,retention_hold
        from photo_rights_evidence where city_ref_id=? and photo_ref_id=? order by checked_at desc,id desc
        """).params(city, photo).query((rs, row) -> new Evidence(rs.getString("id"), rs.getString("checked_by"),
            instant(rs, "checked_at"), json.readTree(rs.getString("rights_snapshot")), rs.getBoolean("has_file"),
            instant(rs, "last_public_end_at"), rs.getBoolean("retention_hold"))).list();
  }

  public int hold(long city, long photo, boolean hold) {
    return jdbc.sql("""
        update photo_rights_evidence set retention_hold=? where city_ref_id=? and photo_ref_id=?
        """).params(hold, city, photo).update();
  }

  public Optional<String> originalKey(long city, long photo) {
    return jdbc.sql("select original_key from photo_asset where city_id=? and id=? and original_key is not null")
        .params(city, photo).query(String.class).optional();
  }

  public Optional<String> evidenceKey(long city, long photo, long evidence) {
    return jdbc.sql("""
        select evidence_key from photo_rights_evidence
        where city_ref_id=? and photo_ref_id=? and id=? and evidence_key is not null
        """).params(city, photo, evidence).query(String.class).optional();
  }
}
