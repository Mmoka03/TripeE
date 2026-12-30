package com.tripee.backend.admin;

import com.tripee.backend.service.admin.EditLockService;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;

/** 저장소 테스트에서 편집권의 세션 연결을 확인하고 공개 도시를 구성하는 도구를 제공함. */
final class RepositoryFixtures {
  private RepositoryFixtures() {}

  /** 세션의 편집권 목록에 해당 도시가 남아 있는지 확인함. */
  static boolean hasBinding(MockHttpSession session, long city) {
    Map<?, ?> bindings = (Map<?, ?>) session.getAttribute(EditLockService.class.getName() + ".bindings");
    return bindings != null && bindings.containsKey(city);
  }

  /** 도시 리비전에 안전 공개본을 연결하고 초안 참조를 비워 게시가 끝난 상태를 재현함. */
  static void publish(JdbcClient jdbc, long city, long revision) {
    long safety = jdbc.sql("""
        insert into safety_revision(city_id, created_by, published_at, published_by)
        values (:city, 1, current_timestamp, 1) returning id
        """).param("city", city).query(Long.class).single();
    jdbc.sql("""
        update city_revision set published_at=current_timestamp, published_by=1,
          safety_revision_at_publish_id=:safety where id=:revision
        """).param("safety", safety).param("revision", revision).update();
    jdbc.sql("""
        update city set visibility='PUBLIC', draft_revision_id=null, published_revision_id=:revision,
          published_safety_revision_id=:safety where id=:city
        """).param("revision", revision).param("safety", safety).param("city", city).update();
  }
}
