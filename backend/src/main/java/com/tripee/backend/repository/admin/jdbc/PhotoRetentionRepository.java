package com.tripee.backend.repository.admin.jdbc;

import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 사진 연결 이력과 증빙 보존 기간을 기준으로 정리 대상을 선별하고 파일 삭제를 예약함. */
@Repository
@Profile("postgres")
public class PhotoRetentionRepository {
  private final JdbcClient jdbc;
  private final PhotoRightsRepository photos;

  /**
   * 사진과 증빙의 정리 대상 확인 및 파일 삭제 예약을 구성함.
   *
   * @param jdbc 호출자의 트랜잭션에 참여하는 JDBC 클라이언트
   * @param photos 권리 변경과 같은 순서로 도시·사진·증빙을 잠그는 저장소
   */
  public PhotoRetentionRepository(JdbcClient jdbc, PhotoRightsRepository photos) {
    this.jdbc = jdbc;
    this.photos = photos;
  }

  /**
   * 정리할 사진과 보존 증빙을 같은 도시 및 사진 ID로 식별함.
   *
   * @param city 사진이 속했던 도시의 참조 ID
   * @param photo 정리 대상 사진의 참조 ID
   */
  public record Ref(long city, long photo) {}

  /** 한 번이라도 리비전에 연결된 사진은 현재 연결이 없어도 미사용 업로드로 취급하지 않음. */
  private static final String UNLINKED = """
      a.uploaded_at <= now() - interval '24 hours' and a.first_linked_at is null
      and not exists (select 1 from revision_photo r where r.photo_asset_id=a.id)
      """;

  /**
   * 업로드 후 24시간 이상 어느 리비전에도 연결된 적 없는 사진을 오래된 순서로 최대 100건 조회함.
   *
   * @return 업로드 시각과 사진 ID 순으로 정렬한 미연결 사진 목록
   */
  public List<Ref> unlinked() {
    return jdbc.sql("select a.city_id,a.id from photo_asset a where " + UNLINKED + " order by a.uploaded_at,a.id limit 100")
        .query((rs, row) -> new Ref(rs.getLong(1), rs.getLong(2))).list();
  }

  /**
   * 도시와 사진을 잠근 뒤 미연결 조건을 다시 확인하고 삭제된 사진의 표시용 파일과 원본을 정리 대기열에 등록함.
   *
   * @param ref 후보 조회로 얻은 도시와 사진의 참조 ID 쌍
   */
  @Transactional
  public void removeUnlinked(Ref ref) {
    photos.lock(ref.city(), ref.photo());
    jdbc.sql("""
        with removed as (
          delete from photo_asset a where a.city_id=? and a.id=? and
        """ + UNLINKED + """
          returning a.storage_key,a.large_key,a.original_key
        )
        insert into photo_cleanup_job(storage_key)
        select k from removed, lateral unnest(array[storage_key,large_key,original_key]) k
        where k is not null on conflict do nothing
        """).params(ref.city(), ref.photo()).update();
  }

  /** 한 사진의 증빙 하나라도 폐기 보류 중이거나 사진이 다시 공개됐다면 나머지 증빙까지 보존함. */
  private static final String EXPIRED = """
      e.last_public_end_at <= now() - :days * interval '24 hours'
      and not e.retention_hold and not exists (
        select 1 from photo_rights_evidence h where h.city_ref_id=e.city_ref_id
        and h.photo_ref_id=e.photo_ref_id and h.retention_hold)
      and not exists (
        select 1 from city c join revision_photo p on p.revision_id=c.published_revision_id
        join photo_asset a on a.id=p.photo_asset_id and a.city_id=c.id
        where c.id=e.city_ref_id and a.id=e.photo_ref_id and c.visibility='PUBLIC'
        and a.rights_checked_at is not null and a.blocked_at is null)
      """;

  /**
   * 보존 기간이 지난 증빙 중 재공개되거나 보존 보류 중인 사진을 제외하고 도시와 사진 ID 쌍을 최대 100개 조회함.
   *
   * @param days 공개 종료 후 보존 일수. 0 이하면 만료 정리를 비활성화함
   * @return 만료 대상이 남아 있는 도시·사진 ID의 중복 없는 목록. 정리가 비활성화되면 빈 목록
   */
  public List<Ref> expired(int days) {
    if (days <= 0) return List.of();
    return jdbc.sql("select distinct e.city_ref_id,e.photo_ref_id from photo_rights_evidence e where " + EXPIRED
        + " order by e.city_ref_id,e.photo_ref_id limit 100").param("days", days)
        .query((rs, row) -> new Ref(rs.getLong(1), rs.getLong(2))).list();
  }

  /**
   * 증빙을 잠근 뒤 만료 조건을 다시 확인해 삭제하고 첨부 파일이 있는 경우에만 정리를 예약함.
   *
   * @param ref 후보 조회로 얻은 도시와 사진의 참조 ID 쌍
   * @param days 공개 종료 후 보존 일수. 0 이하면 만료 정리를 비활성화함
   */
  @Transactional
  public void removeExpired(Ref ref, int days) {
    if (days <= 0) return;
    // 후보 조회 이후의 보류 요청을 반영하도록 권리 관리와 같은 순서로 잠근 뒤 삭제 조건을 다시 적용함.
    photos.lockEvidence(ref.city(), ref.photo());
    jdbc.sql("""
        with removed as (
          delete from photo_rights_evidence e where e.city_ref_id=:city and e.photo_ref_id=:photo and
        """ + EXPIRED + """
          returning e.evidence_key
        )
        insert into photo_cleanup_job(storage_key)
        select evidence_key from removed where evidence_key is not null on conflict do nothing
        """).param("city", ref.city()).param("photo", ref.photo()).param("days", days).update();
  }
}
