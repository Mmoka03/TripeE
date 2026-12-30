package com.tripee.backend.admin;

import com.tripee.backend.service.admin.EditLockService;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;

/** 저장소 테스트에서 편집권의 세션 연결을 확인하고 공개 도시를 구성하는 도구를 제공함. */
final class RepositoryFixtures {
  /** 저장소 검증을 위한 세션 조회와 게시 준비 작업을 정적 메서드로 제공함. */
  private RepositoryFixtures() {}

  /**
   * 세션의 편집권 목록에 해당 도시가 남아 있는지 확인함.
   *
   * @param session 편집권 발급 시 사용한 모의 로그인 세션
   * @param city 세션에서 찾을 도시 ID
   * @return 해당 도시의 편집권 연결이 세션에 남아 있으면 참
   */
  static boolean hasBinding(MockHttpSession session, long city) {
    Map<?, ?> bindings = (Map<?, ?>) session.getAttribute(EditLockService.class.getName() + ".bindings");
    return bindings != null && bindings.containsKey(city);
  }

  /**
   * 도시 리비전에 안전 공개본을 연결하고 초안 참조를 비워 게시가 끝난 상태를 재현함.
   *
   * @param jdbc 테스트 데이터에 접근할 앱 계정의 SQL 클라이언트
   * @param city 공개 상태로 전환할 도시 ID
   * @param revision 안전정보와 연결해 공개본으로 설정할 도시 리비전 ID
   */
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
