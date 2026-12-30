package com.tripee.backend.config.admin;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 세션과 편집권의 만료 시각을 일관되게 계산할 수 있도록 시간 기준을 제공함. */
@Configuration(proxyBeanMethods = false)
public class AdminClock {
  /** 관리자 기능에서 공통으로 사용할 UTC 시스템 시계를 반환함. */
  @Bean
  public Clock clock() {
    return Clock.systemUTC();
  }
}
