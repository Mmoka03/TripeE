package com.tripee.backend;

import com.tripee.backend.config.admin.AdminSecurity;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 관리자 API와 공개 API를 함께 구동하고 예약 작업을 활성화함. */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EnableScheduling
@Import(AdminSecurity.class)
public class TripeEApplication {
  /**
   * 실행 인자를 Spring Boot에 전달해 애플리케이션을 시작함.
   *
   * @param args 활성 프로필과 실행 시 설정을 덮어쓸 수 있는 명령행 인자
   */
  public static void main(String[] args) {
    // 활성 프로필에 따라 외부 DB 없이 시작하거나 PostgreSQL 전용 API와 예약 작업을 함께 구성함.
    SpringApplication.run(TripeEApplication.class, args);
  }
}
