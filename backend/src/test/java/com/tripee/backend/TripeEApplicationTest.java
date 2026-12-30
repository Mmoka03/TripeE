package com.tripee.backend;

import org.junit.jupiter.api.Tag;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** 임의 포트로 전체 애플리케이션을 기동해 내장 웹 서버를 검증함. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("integration")
class TripeEApplicationTest {
  /**
   * 웹 서버가 시작되면 운영체제가 할당한 양수 포트가 주입되는지 확인함.
   *
   * @param port 테스트 웹 서버가 실제로 바인딩한 임의 포트
   */
  @Test
  void startsTheWebServer(@LocalServerPort int port) {
    assertTrue(port > 0);
  }
}
