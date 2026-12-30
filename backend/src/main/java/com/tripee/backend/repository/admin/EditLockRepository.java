package com.tripee.backend.repository.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.EditLeasePolicy;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 도시 행 잠금과 관리자별 편집권의 발급, 만료 연장 및 해제를 담당함. */
@Repository
@Profile("postgres")
public class EditLockRepository {
  private final JdbcClient jdbc;

  /**
   * 도시 행과 편집권을 같은 트랜잭션에서 다루도록 구성함.
   *
   * @param jdbc 호출자의 트랜잭션에 참여하는 JDBC 클라이언트
   */
  public EditLockRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * 동일 도시의 변경을 직렬화하도록 트랜잭션 종료까지 도시 행을 잠그고 도시가 없으면 요청을 거절함.
   *
   * @param cityId 대상 도시 ID
   * @throws ApiException 잠글 도시가 존재하지 않는 경우
   */
  public void lockCity(long cityId) {
    boolean exists = jdbc.sql("SELECT id FROM city WHERE id = :id FOR UPDATE")
        .param("id", cityId).query(Long.class).optional().isPresent();
    if (!exists) throw new ApiException(HttpStatus.NOT_FOUND, "CITY_NOT_FOUND", "도시를 찾을 수 없어요.");
  }

  /**
   * 세션 정리 중 이미 삭제된 도시는 건너뛰고 남아 있는 도시 행만 잠금 처리함.
   *
   * @param cityId 대상 도시 ID
   */
  public void lockCityIfPresent(long cityId) {
    jdbc.sql("SELECT id FROM city WHERE id = :id FOR UPDATE")
        .param("id", cityId).query(Long.class).optional();
  }

  /**
   * 새로 발급된 편집권을 보호하기 위해 토큰 해시까지 일치하는 편집권만 삭제함.
   *
   * @param cityId 대상 도시 ID
   * @param hash 종료하는 세션이 해당 도시에 대해 보관 중인 토큰 해시
   */
  public void deleteIfTokenMatches(long cityId, String hash) {
    jdbc.sql("DELETE FROM city_edit_lock WHERE city_id = :id AND lease_token_hash = :hash")
        .param("id", cityId).param("hash", hash).update();
  }

  /**
   * 만료 여부를 호출자가 판단하도록 저장된 소유자, 편집기 ID, 토큰 해시와 만료 시각을 반환함.
   *
   * @param cityId 대상 도시 ID
   * @return 만료된 편집권도 포함한 저장 상태. 등록된 편집권이 없으면 빈 결과
   */
  public Optional<Lock> find(long cityId) {
    return jdbc.sql("""
        SELECT l.owner_admin_id, a.display_name, l.editor_instance_id, l.lease_token_hash, l.expires_at
        FROM city_edit_lock l JOIN admin_account a ON a.id = l.owner_admin_id
        WHERE l.city_id = :id
        """).param("id", cityId).query((r, n) -> new Lock(r.getLong("owner_admin_id"),
            r.getString("display_name"), r.getObject("editor_instance_id", UUID.class),
            r.getString("lease_token_hash"), r.getObject("expires_at", OffsetDateTime.class).toInstant())).optional();
  }

  /**
   * 도시별로 편집권을 등록하거나 교체하고 발급 시각을 기준으로 만료 시각을 설정함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param editorId 편집 창을 구별하는 UUID
   * @param tokenHash 창에 발급한 편집권 토큰의 해시
   * @param now 편집권 발급 기준이 되는 서버 시각
   */
  public void save(long cityId, long actorId, UUID editorId, String tokenHash, Instant now) {
    // 도시마다 한 행만 유지하므로 호출자가 도시 행을 잠근 상태에서 발급 또는 재개 조건을 확인해야 함.
    jdbc.sql("""
        INSERT INTO city_edit_lock(city_id, owner_admin_id, editor_instance_id, lease_token_hash,
          acquired_at, last_heartbeat_at, expires_at)
        VALUES (:city, :actor, :editor, :hash, :now, :now, :expires)
        ON CONFLICT (city_id) DO UPDATE SET owner_admin_id = EXCLUDED.owner_admin_id,
          editor_instance_id = EXCLUDED.editor_instance_id, lease_token_hash = EXCLUDED.lease_token_hash,
          acquired_at = EXCLUDED.acquired_at, last_heartbeat_at = EXCLUDED.last_heartbeat_at,
          expires_at = EXCLUDED.expires_at
        """).param("city", cityId).param("actor", actorId).param("editor", editorId)
        .param("hash", tokenHash).param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
        .param("expires", OffsetDateTime.ofInstant(EditLeasePolicy.expiresAt(now), ZoneOffset.UTC)).update();
  }

  /**
   * 소유자와 토큰을 유지하고 마지막 접속 확인 시각을 기준으로 만료 시각을 연장함.
   *
   * @param cityId 대상 도시 ID
   * @param now 서버 시각 역행을 보정한 마지막 연결 확인 시각
   */
  public void renew(long cityId, Instant now) {
    // 도시 ID만으로 갱신하므로 호출자가 같은 트랜잭션에서 기존 토큰과 유효 기간을 먼저 확인해야 함.
    jdbc.sql("""
        UPDATE city_edit_lock SET last_heartbeat_at = :now, expires_at = :expires WHERE city_id = :id
        """).param("id", cityId).param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
        .param("expires", OffsetDateTime.ofInstant(EditLeasePolicy.expiresAt(now), ZoneOffset.UTC)).update();
  }

  /**
   * 호출자가 소유권을 확인한 도시의 편집권 행을 삭제함.
   *
   * @param cityId 대상 도시 ID
   */
  public void delete(long cityId) {
    jdbc.sql("DELETE FROM city_edit_lock WHERE city_id = :id").param("id", cityId).update();
  }

  /**
   * 관리자 및 편집기별 소유권 검증에 필요한 토큰 해시와 만료 정보를 제공함.
   *
   * @param actorId 편집권을 가진 관리자 ID
   * @param displayName 편집권 소유자의 표시 이름
   * @param editorId 편집 창을 구별하는 UUID
   * @param tokenHash 창에 발급한 편집권 토큰의 해시
   * @param expiresAt 이 시각부터 편집 요청을 거부할 만료 시각
   */
  public record Lock(long actorId, String displayName, UUID editorId, String tokenHash, Instant expiresAt) {}
}
