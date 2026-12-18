package com.tripee.backend.repository.admin.jdbc;

import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Profile("postgres")
public class PhotoRetentionRepository {
  private final JdbcClient jdbc;
  private final PhotoRightsRepository photos;

  public PhotoRetentionRepository(JdbcClient jdbc, PhotoRightsRepository photos) {
    this.jdbc = jdbc;
    this.photos = photos;
  }

  public record Ref(long city, long photo) {}

  private static final String UNLINKED = """
      a.uploaded_at <= now() - interval '24 hours' and a.first_linked_at is null
      and not exists (select 1 from revision_photo r where r.photo_asset_id=a.id)
      """;

  public List<Ref> unlinked() {
    return jdbc.sql("select a.city_id,a.id from photo_asset a where " + UNLINKED + " order by a.uploaded_at,a.id limit 100")
        .query((rs, row) -> new Ref(rs.getLong(1), rs.getLong(2))).list();
  }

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

  public List<Ref> expired(int days) {
    if (days <= 0) return List.of();
    return jdbc.sql("select distinct e.city_ref_id,e.photo_ref_id from photo_rights_evidence e where " + EXPIRED
        + " order by e.city_ref_id,e.photo_ref_id limit 100").param("days", days)
        .query((rs, row) -> new Ref(rs.getLong(1), rs.getLong(2))).list();
  }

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
