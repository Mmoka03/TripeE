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
  private static final QAuditEventEntity E = QAuditEventEntity.auditEventEntity;
  private static final QAdminAccountEntity A = QAdminAccountEntity.adminAccountEntity;
  private final JPAQueryFactory queries;
  private final ObjectMapper json;

  public QuerydslAuditRepository(JPAQueryFactory queries, ObjectMapper json) {
    this.queries = queries;
    this.json = json;
  }

  /** 이벤트 요약에 스냅샷 형식 버전과 변경 전후 JSON을 추가해 상세 이력을 구성함. */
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

  /** 선택한 도시와 기준 ID 조건에 맞는 감사 이벤트의 요약만 ID 내림차순으로 조회함. */
  @Override
  public List<JsonNode> list(Long cityId, Long before, int fetchLimit) {
    // 목록에서는 큰 JSON 스냅샷을 읽지 않음.
    return queries.select(E.id, E.cityRefId, E.revisionRefId, E.safetyRevisionRefId, A.id, A.displayName,
            E.action, E.occurredAt)
        .from(E).join(A).on(A.id.eq(E.actorId))
        .where(cityId == null ? null : E.cityRefId.eq(cityId), before == null ? null : E.id.lt(before))
        .orderBy(E.id.desc()).limit(fetchLimit).fetch().stream().<JsonNode>map(this::summary).toList();
  }

  /** 대상 도시와 리비전의 참조 ID, 작업자, 작업 종류 및 시각을 목록과 상세의 공통 형식으로 변환함. */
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

  private ObjectNode actor(Tuple row) {
    return json.createObjectNode().put("id", text(row.get(A.id))).put("displayName", row.get(A.displayName));
  }

  /** 게시된 리비전에 연결된 마지막 PUBLISH 이벤트의 스냅샷과 리비전의 게시자를 함께 조회함. */
  @Override
  public Optional<JsonNode> historicalPublication(long cityId, long revisionId) {
    QCityEntity c = QCityEntity.cityEntity;
    QCityRevisionEntity r = QCityRevisionEntity.cityRevisionEntity;
    var latest = new QAuditEventEntity("latestPublication");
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

  private JsonNode snapshot(String value) { return value == null ? json.nullNode() : json.readTree(value); }
  private static String text(Long value) { return value == null ? null : value.toString(); }
}
