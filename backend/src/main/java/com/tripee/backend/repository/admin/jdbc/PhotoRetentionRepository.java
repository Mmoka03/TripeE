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

  public PhotoRetentionRepository(JdbcClient jdbc, PhotoRightsRepository photos) {
    this.jdbc = jdbc;
    this.photos = photos;
  }

  /** 정리할 사진과 보존 증빙을 같은 도시 및 사진 ID로 식별함. */
  public record Ref(long city, long photo) {}

  private static final String UNLINKED = """
      a.uploaded_at <= now() - interval '24 hours' and a.first_linked_at is null
      and not exists (select 1 from revision_photo r where r.photo_asset_id=a.id)
      """;

  /** 업로드 후 24시간 이상 어느 리비전에도 연결된 적 없는 사진을 오래된 순서로 최대 100건 조회함. */
  public List<Ref> unlinked() {
    return jdbc.sql("select a.city_id,a.id from photo_asset a where " + UNLINKED + " order by a.uploaded_at,a.id limit 100")
        .query((rs, row) -> new Ref(rs.getLong(1), rs.getLong(2))).list();
  }

  /** 도시와 사진을 잠근 뒤 미연결 조건을 다시 확인하고 삭제된 사진의 표시용 파일과 원본을 정리 대기열에 등록함. */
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

  /** 보존 기간이 지난 증빙 중 재공개되거나 보존 보류 중인 사진을 제외하고 도시와 사진 ID 쌍을 최대 100개 조회함. */
  public List<Ref> expired(int days) {
    if (days <= 0) return List.of();
    return jdbc.sql("select distinct e.city_ref_id,e.photo_ref_id from photo_rights_evidence e where " + EXPIRED
        + " order by e.city_ref_id,e.photo_ref_id limit 100").param("days", days)
        .query((rs, row) -> new Ref(rs.getLong(1), rs.getLong(2))).list();
  }

  /** 증빙을 잠근 뒤 만료 조건을 다시 확인해 삭제하고 첨부 파일이 있는 경우에만 정리를 예약함. */
  @Transactional
  public void removeExpired(Ref ref, int days) {
    if (days <= 0) return;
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
