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

  /**
   * 사진별 권리 정보와 증빙을 조회하고 변경 이력을 저장할 수 있도록 구성함.
   *
   * @param jdbc 호출자의 트랜잭션에 참여하는 JDBC 클라이언트
   * @param json 검수 당시의 권리 스냅샷을 JSON으로 읽을 매퍼
   */
  public PhotoRightsRepository(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /**
   * 권리 정보와 버전, 현재 공개 여부, 원본 보유 및 같은 도시 내 중복 여부를 전달함.
   *
   * @param id 등록한 사진 자산 ID
   * @param cityId 대상 도시 ID
   * @param imageUrl 기본 크기로 가공한 사진의 조회 주소
   * @param largeImageUrl 확대용으로 가공한 사진의 조회 주소
   * @param sourceKind 직접 촬영 또는 외부 라이선스 등 출처 유형. 기존 미분류 사진은 {@code null}
   * @param workTitle 작품명. 입력되지 않았으면 {@code null}
   * @param sourceUrl 사진 원문 주소. 외부 출처가 없으면 {@code null}
   * @param creatorName 출처에 표기한 저작자 이름
   * @param licenseName 이용 허락의 명칭과 버전
   * @param licenseUrl 해당 라이선스의 공식 주소
   * @param usageNote 이용 근거 및 조건을 기록하는 내부 메모
   * @param rightsCheckedAt 최근 권리 검수 시각. 미검수 또는 차단 후 재검수 전에는 {@code null}
   * @param blockedAt 공개를 차단한 시각. 차단하지 않았으면 {@code null}
   * @param rightsVersion 정정·재검수·차단 해제 요청에서 대조할 권리 버전
   * @param publiclyVisible 공개 도시의 현재 게시본에 연결되고 검수를 마친 미차단 사진이면 참
   * @param hasOriginal 원본 저장 키가 남아 있으면 참
   * @param duplicate 같은 도시에 원본 해시가 일치하는 다른 사진이 있으면 참
   */
  public record Asset(String id, String cityId, String imageUrl, String largeImageUrl,
                      String sourceKind, String workTitle, String sourceUrl, String creatorName,
                      String licenseName, String licenseUrl, String usageNote, Instant rightsCheckedAt,
                      Instant blockedAt, String rightsVersion, boolean publiclyVisible,
                      boolean hasOriginal, boolean duplicate) {}
  /**
   * 검수 당시 권리 정보와 검수자, 첨부 여부 및 공개 종료 후 보존 상태를 전달함.
   *
   * @param id 개별 검수 증빙 ID
   * @param checkedBy 검수한 관리자 ID
   * @param checkedAt 이 증빙에 해당하는 검수 시각
   * @param rightsSnapshot 검수 당시의 권리 정보와 이미지 처리 내역
   * @param hasFile 증빙 파일의 저장 키가 기록되어 있으면 참
   * @param lastPublicEndAt 증빙 보존 기간을 계산할 마지막 공개 종료 시각. 기록이 없으면 {@code null}
   * @param retentionHold 보존 기간이 지나도 증빙 폐기를 보류하면 참
   */
  public record Evidence(String id, String checkedBy, Instant checkedAt, JsonNode rightsSnapshot,
                         boolean hasFile, Instant lastPublicEndAt, boolean retentionHold) {}

  /** 과거 게시 이력만으로 공개 여부를 판단하지 않도록 현재 게시본의 연결과 사진 자체의 검수 상태를 함께 확인함. */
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

  /**
   * 미검수나 미차단 상태를 시각과 구분할 수 있도록 SQL NULL을 유지함.
   *
   * @param rs 사진 또는 증빙의 현재 조회 행
   * @param name 변환할 시각 열 이름
   * @return 해당 열의 절대 시각. SQL NULL은 {@code null}
   * @throws SQLException 시각 열을 읽을 수 없는 경우
   */
  private static Instant instant(ResultSet rs, String name) throws SQLException {
    Timestamp timestamp = rs.getTimestamp(name);
    return timestamp == null ? null : timestamp.toInstant();
  }

  /**
   * 사진 ID로 두 크기의 미디어 URL을 만들고 권리 정보와 조회 시점의 공개 상태를 구성함.
   *
   * @param rs 현재 행을 가리키는 사진 조회 결과
   * @param row JDBC가 전달한 행 번호. 사진 식별에는 사용하지 않음
   * @return 파일 저장 키를 노출하지 않는 권리 관리용 사진 정보
   * @throws SQLException 사진 정보의 열을 읽을 수 없는 경우
   */
  private static Asset asset(ResultSet rs, int row) throws SQLException {
    String id = rs.getString("id");
    String url = "/api/v1/media/photo-assets/" + id;
    return new Asset(id, rs.getString("city_id"), url, url + "/large", rs.getString("source_kind"),
        rs.getString("work_title"), rs.getString("source_url"), rs.getString("creator_name"),
        rs.getString("license_name"), rs.getString("license_url"), rs.getString("usage_note"),
        instant(rs, "rights_checked_at"), instant(rs, "blocked_at"), rs.getString("rights_version"),
        rs.getBoolean("publicly_visible"), rs.getBoolean("has_original"), rs.getBoolean("duplicate"));
  }

  /**
   * 도시에 등록된 모든 사진에 대해 권리 상태와 공개 여부를 ID 순으로 조회함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @return 권리 관리 대상 사진 목록. 연결된 사진이 없으면 빈 목록
   */
  public List<Asset> list(long city) {
    return jdbc.sql(SELECT + " order by a.id").param("city", city).query(PhotoRightsRepository::asset).list();
  }

  /**
   * 도시와 사진 ID가 모두 일치할 때만 해당 사진의 권리 정보와 버전을 반환함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   * @return 현재 권리 상태를 포함한 사진. 도시와 사진 ID가 함께 일치하지 않으면 빈 결과
   */
  public Optional<Asset> find(long city, long photo) {
    return jdbc.sql(SELECT + " and a.id=:photo").param("city", city).param("photo", photo)
        .query(PhotoRightsRepository::asset).optional();
  }

  /**
   * 도시와 사진 순으로 행을 잠그며 삭제 후에도 남는 증빙을 처리할 수 있도록 행이 없어도 잠금 절차를 계속함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   */
  public void lock(long city, long photo) {
    jdbc.sql("select id from city where id=? for update").param(city).query(Long.class).optional();
    jdbc.sql("select id from photo_asset where city_id=? and id=? for update")
        .params(city, photo).query(Long.class).optional();
  }

  /**
   * 사진 삭제 후에도 보류와 만료 처리가 같은 순서를 따르도록 도시와 사진의 잠금 절차를 거쳐 증빙을 ID순으로 잠금.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   */
  public void lockEvidence(long city, long photo) {
    lock(city, photo);
    jdbc.sql("select id from photo_rights_evidence where city_ref_id=? and photo_ref_id=? order by id for update")
        .params(city, photo).query(Long.class).list();
  }

  /**
   * 표시용 파일과 원본의 저장 키, 원본 해시 및 검수한 권리 정보를 등록하고 사진 ID를 반환함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param panel 패널용 이미지 저장 키
   * @param large 확대용 이미지 저장 키
   * @param original 비공개 원본 파일의 저장 키
   * @param sha 같은 도시의 중복 업로드를 판별할 원본 SHA-256 해시
   * @param rights 출처 유형과 이용 조건을 포함한 검수 완료 메타데이터
   * @return DB에서 새로 발급한 사진 ID
   */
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

  /**
   * 차단 상태를 유지한 채 권리 버전을 1 올리고 재검수한 권리 정보와 확인 시각을 저장함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   * @param rights 출처 유형과 이용 조건을 포함한 검수 완료 메타데이터
   */
  public void review(long city, long photo, JsonNode rights) {
    // 차단 해제는 별도 요청이므로 검수 완료 후에도 차단 시각을 바꾸지 않음.
    jdbc.sql("""
        update photo_asset set source_kind=r."sourceKind",work_title=r."workTitle",source_url=r."sourceUrl",
          creator_name=r."creatorName",license_name=r."licenseName",license_url=r."licenseUrl",
          usage_note=r."usageNote",rights_checked_at=now(),rights_version=rights_version+1
        from jsonb_to_record(cast(? as jsonb)) as r("sourceKind" text,"workTitle" text,"sourceUrl" text,
          "creatorName" text,"licenseName" text,"licenseUrl" text,"usageNote" text)
        where city_id=? and id=?
        """).params(rights.toString(), city, photo).update();
  }

  /**
   * 검수 시각과 차단 상태는 유지하고 작가명을 정정한 뒤 권리 버전을 갱신함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   * @param creator 정정한 저작자 표시 이름
   */
  public void correct(long city, long photo, String creator) {
    jdbc.sql("update photo_asset set creator_name=?, rights_version=rights_version+1 where city_id=? and id=?")
        .params(creator, city, photo).update();
  }

  /**
   * 차단 시각을 기록하고 기존 검수 시각을 비워 재검수가 필요하도록 권리 상태와 버전을 변경함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   */
  public void block(long city, long photo) {
    jdbc.sql("""
        update photo_asset set blocked_at=now(),rights_checked_at=null,rights_version=rights_version+1
        where city_id=? and id=?
        """).params(city, photo).update();
  }

  /**
   * 기존 검수 기록을 유지한 채 차단 시각을 지우고 권리 버전을 갱신함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   */
  public void release(long city, long photo) {
    jdbc.sql("update photo_asset set blocked_at=null,rights_version=rights_version+1 where city_id=? and id=?")
        .params(city, photo).update();
  }

  /**
   * 사진 권리 변경 전후 데이터를 작업자와 도시 및 작업 종류에 연결해 감사 이력에 저장함.
   *
   * @param actor 권리 조치를 수행한 관리자 ID
   * @param city 사진이 속한 도시의 참조 ID
   * @param action 차단·정정·검수·해제를 구분하는 감사 동작 코드
   * @param before 비공개 파일 키와 내부 메모를 제외한 변경 전 권리 정보
   * @param after 동일한 공개 범위로 추린 변경 후 권리 정보
   */
  public void audit(long actor, long city, String action, JsonNode before, JsonNode after) {
    jdbc.sql("""
        insert into audit_event(actor_id,city_ref_id,action,before_data,after_data)
        values(?,?,?,cast(? as jsonb),cast(? as jsonb))
        """).params(actor, city, action, before.toString(), after.toString()).update();
  }

  /**
   * 현재 검수 시각과 작업자를 새 증빙에 기록하고 기존 증빙 중 하나라도 보존 보류 상태이면 이를 승계함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   * @param actor 권리 조치를 수행한 관리자 ID
   * @param snapshot 이후 권리 변경과 무관하게 보존할 검수 당시의 조건과 처리 내역
   * @param key 첨부할 증빙의 비공개 저장 키. 파일이 없으면 {@code null}
   */
  public void recordEvidence(long city, long photo, long actor, JsonNode snapshot, String key) {
    // 같은 사진의 새 검수 기록도 기존 분쟁 대응용 폐기 보류의 적용 범위에 포함함.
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

  /**
   * 사진이 삭제된 후에도 도시와 사진 참조 ID로 증빙을 최신 검수 순으로 조회함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   * @return 검수 시각 내림차순의 보존 증빙 목록. 같은 시각이면 큰 증빙 ID가 먼저 옴
   */
  public List<Evidence> evidence(long city, long photo) {
    // 삭제된 도시의 증빙도 조회할 수 있도록 도시나 사진 테이블을 조인하지 않고 보존한 참조 ID만 사용함.
    return jdbc.sql("""
        select id,checked_by,checked_at,rights_snapshot,evidence_key is not null as has_file,
               last_public_end_at,retention_hold
        from photo_rights_evidence where city_ref_id=? and photo_ref_id=? order by checked_at desc,id desc
        """).params(city, photo).query((rs, row) -> new Evidence(rs.getString("id"), rs.getString("checked_by"),
            instant(rs, "checked_at"), json.readTree(rs.getString("rights_snapshot")), rs.getBoolean("has_file"),
            instant(rs, "last_public_end_at"), rs.getBoolean("retention_hold"))).list();
  }

  /**
   * 한 사진의 모든 증빙에 동일한 보존 보류 상태를 적용하고 갱신된 행 수를 반환함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   * @param hold 자동 폐기를 보류하면 참, 보류를 해제하면 거짓
   * @return 조건에 일치한 증빙 수. 대상이 없으면 0
   */
  public int hold(long city, long photo, boolean hold) {
    return jdbc.sql("""
        update photo_rights_evidence set retention_hold=? where city_ref_id=? and photo_ref_id=?
        """).params(hold, city, photo).update();
  }

  /**
   * 해당 도시의 사진에 원본 파일이 등록된 경우에만 원본 저장 키를 반환함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   * @return 비공개 원본 저장 키. 해당 자산이나 원본이 없으면 빈 결과
   */
  public Optional<String> originalKey(long city, long photo) {
    return jdbc.sql("select original_key from photo_asset where city_id=? and id=? and original_key is not null")
        .params(city, photo).query(String.class).optional();
  }

  /**
   * 도시와 사진의 참조 ID 및 증빙 ID가 일치하고 첨부 파일이 있을 때만 저장 키를 조회함.
   *
   * @param city 사진이 속한 도시의 참조 ID
   * @param photo 해당 도시에 등록한 사진의 참조 ID
   * @param evidence 보존 중인 개별 증빙 ID
   * @return 지정한 검수 건의 첨부 파일 키. 참조가 다르거나 파일 키가 없으면 빈 결과
   */
  public Optional<String> evidenceKey(long city, long photo, long evidence) {
    return jdbc.sql("""
        select evidence_key from photo_rights_evidence
        where city_ref_id=? and photo_ref_id=? and id=? and evidence_key is not null
        """).params(city, photo, evidence).query(String.class).optional();
  }
}
