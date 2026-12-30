package com.tripee.backend.config.admin;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 세션과 편집권의 만료 시각을 일관되게 계산할 수 있도록 시간 기준을 제공함. */
@Configuration(proxyBeanMethods = false)
public class AdminClock {
  /**
   * 관리자 기능에서 공통으로 사용할 UTC 시스템 시계를 반환함.
   *
   * @return 서버의 로컬 시간대에 영향을 받지 않는 UTC 기준 시계
   */
  @Bean
  public Clock clock() {
    // 시각이 필요한 서비스에서 시스템 시간을 직접 읽지 않도록 하여 테스트에서 고정 시계로 교체할 수 있게 함.
    return Clock.systemUTC();
  }
}
