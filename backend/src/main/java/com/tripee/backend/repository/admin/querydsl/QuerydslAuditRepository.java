package com.tripee.backend.repository.admin.querydsl;

import com.querydsl.core.Tuple;
import com.querydsl.jpa.JPAExpressions;
import com.querydsl.jpa.impl.JPAQueryFactory;
import com.tripee.backend.entity.admin.QAdminAccountEntity;
import com.tripee.backend.entity.admin.QAuditEventEntity;
import com.tripee.backend.entity.city.QCityEntity;
import com.tripee.backend.entity.city.QCityRevisionEntity;
import com.tripee.backend.repository.admin.AuditRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** 관리자 작업 이력과 게시 당시의 스냅샷을 읽기 전용 트랜잭션에서 조회함. */
@Repository
@Profile("postgres")
@Transactional(readOnly = true)
public class QuerydslAuditRepository implements AuditRepository {
  /** 도시 삭제 이후에도 조회할 수 있도록 독립적으로 보존하는 감사 이벤트의 쿼리 경로임. */
  private static final QAuditEventEntity E = QAuditEventEntity.auditEventEntity;
  /** 감사 작업자 또는 당시 게시자의 표시 이름을 연결하기 위한 관리자 계정 경로임. */
  private static final QAdminAccountEntity A = QAdminAccountEntity.adminAccountEntity;
  private final JPAQueryFactory queries;
  private final ObjectMapper json;

  /**
   * 감사 이벤트와 게시 시점의 내용을 조회할 수 있도록 구성함.
   *
   * @param queries 감사 이벤트와 작업자 및 게시 버전을 함께 조회할 쿼리 팩토리
   * @param json 저장된 변경 전후 스냅샷을 복원하고 응답을 구성할 매퍼
   */
  public QuerydslAuditRepository(JPAQueryFactory queries, ObjectMapper json) {
    this.queries = queries;
    this.json = json;
  }

  /**
   * 이벤트 요약에 스냅샷 형식 버전과 변경 전후 JSON을 추가해 상세 이력을 구성함.
   *
   * @param id 도시 관리 또는 게시 작업의 감사 이벤트 ID
   * @return 변경 전후 스냅샷을 포함한 이력. 일치하는 이벤트가 없으면 빈 결과
   */
  @Override
  public Optional<JsonNode> find(long id) {
    Tuple row = queries.select(E.id, E.cityRefId, E.revisionRefId, E.safetyRevisionRefId, A.id, A.displayName,
            E.action, E.occurredAt, E.snapshotSchemaVersion, E.beforeData, E.afterData)
        .from(E).join(A).on(A.id.eq(E.actorId)).where(E.id.eq(id)).fetchOne();
    if (row == null) return Optional.empty();
    ObjectNode node = summary(row);
    node.put("snapshotSchemaVersion", row.get(E.snapshotSchemaVersion));
    node.set("beforeData", snapshot(row.get(E.beforeData)));
    node.set("afterData", snapshot(row.get(E.afterData)));
    return Optional.of(node);
  }

  /**
   * 선택한 도시와 기준 ID 조건에 맞는 감사 이벤트의 요약만 ID 내림차순으로 조회함.
   *
   * @param cityId 삭제된 도시도 검색 가능한 도시 참조 ID. 전체 조회 시 {@code null}
   * @param before 조회할 이벤트 ID의 배타적 상한. 첫 페이지는 {@code null}
   * @param fetchLimit 다음 페이지 확인용 여분을 포함한 최대 조회 건수
   * @return 이벤트 ID 내림차순의 이력 요약 목록. 변경 전후 본문은 제외함
   */
  @Override
  public List<JsonNode> list(Long cityId, Long before, int fetchLimit) {
    // 목록에서는 큰 JSON 스냅샷을 읽지 않음.
    // 삭제된 도시의 이력도 남도록 현재 도시 행과 조인하지 않고 감사 이벤트에 남은 참조 ID를 사용함.
    return queries.select(E.id, E.cityRefId, E.revisionRefId, E.safetyRevisionRefId, A.id, A.displayName,
            E.action, E.occurredAt)
        .from(E).join(A).on(A.id.eq(E.actorId))
        .where(cityId == null ? null : E.cityRefId.eq(cityId), before == null ? null : E.id.lt(before))
        .orderBy(E.id.desc()).limit(fetchLimit).fetch().stream().<JsonNode>map(this::summary).toList();
  }

  /**
   * 대상 도시와 리비전의 참조 ID, 작업자, 작업 종류 및 시각을 목록과 상세의 공통 형식으로 변환함.
   *
   * @param row 감사 이벤트와 작업자를 함께 조회한 한 행
   * @return 목록과 상세에 공통으로 포함되는 감사 이벤트 정보
   */
  private ObjectNode summary(Tuple row) {
    ObjectNode node = json.createObjectNode();
    node.put("id", text(row.get(E.id)));
    node.put("cityRefId", text(row.get(E.cityRefId)));
    node.put("revisionRefId", text(row.get(E.revisionRefId)));
    node.put("safetyRevisionRefId", text(row.get(E.safetyRevisionRefId)));
    node.set("actor", actor(row));
    node.put("action", row.get(E.action));
    node.put("occurredAt", row.get(E.occurredAt).toString());
    return node;
  }

  /**
   * 작업자 정보에서 공개할 필드만 추려 감사 기록과 게시 이력에 넣음.
   *
   * @param row 이벤트 작업자 또는 리비전 게시자가 포함된 조회 결과
   * @return 관리자 ID와 표시 이름만 포함한 JSON 객체
   */
  private ObjectNode actor(Tuple row) {
    return json.createObjectNode().put("id", text(row.get(A.id))).put("displayName", row.get(A.displayName));
  }

  /**
   * 게시된 리비전에 연결된 마지막 PUBLISH 이벤트의 스냅샷과 리비전의 게시자를 함께 조회함.
   *
   * @param cityId 대상 도시 ID
   * @param revisionId 과거에 게시한 일반 리비전 ID
   * @return 게시 시점의 스냅샷과 게시자. 도시나 해당 게시 기록이 없으면 빈 결과
   */
  @Override
  public Optional<JsonNode> historicalPublication(long cityId, long revisionId) {
    QCityEntity c = QCityEntity.cityEntity;
    QCityRevisionEntity r = QCityRevisionEntity.cityRevisionEntity;
    var latest = new QAuditEventEntity("latestPublication");
    // 독립 게시로 달라진 최신 안전정보 대신 일반 게시 시점에 확정된 스냅샷을 사용함.
    Tuple row = queries.select(c.id, r.id, r.revisionNo, r.publishedAt, A.id, A.displayName, E.afterData)
        .from(c).join(r).on(r.cityId.eq(c.id).and(r.id.eq(revisionId)))
        .join(A).on(A.id.eq(r.publishedBy))
        .join(E).on(E.id.eq(JPAExpressions.select(latest.id.max()).from(latest)
            .where(latest.cityRefId.eq(c.id), latest.revisionRefId.eq(r.id), latest.action.eq("PUBLISH"))))
        .where(c.id.eq(cityId), r.publishedAt.isNotNull()).fetchOne();
    if (row == null) return Optional.empty();
    ObjectNode node = json.createObjectNode().put("cityId", text(row.get(c.id))).put("revisionId", text(row.get(r.id)))
        .put("revisionNo", row.get(r.revisionNo)).put("publishedAt", row.get(r.publishedAt).toString());
    node.set("publishedBy", actor(row));
    node.set("snapshot", snapshot(row.get(E.afterData)));
    return Optional.of(node);
  }

  /**
   * 이력에 기록되지 않은 변경 전후 정보도 JSON의 빈 값으로 표현함.
   *
   * @param value DB에서 읽은 스냅샷 문자열. 이력이 한쪽만 기록되면 다른 쪽은 {@code null}
   * @return 저장된 JSON 트리 또는 JSON의 {@code null} 노드
   */
  private JsonNode snapshot(String value) { return value == null ? json.nullNode() : json.readTree(value); }
  /**
   * JSON에서 큰 정수의 정밀도를 보존하고 없는 참조는 비워 둠.
   *
   * @param value 식별자 또는 버전 번호. 연결된 값이 없으면 {@code null}
   * @return 십진수 문자열. 입력이 비어 있으면 {@code null}
   */
  private static String text(Long value) { return value == null ? null : value.toString(); }
}
