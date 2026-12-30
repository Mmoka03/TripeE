package com.tripee.backend.config.admin;

import com.tripee.backend.service.admin.ExperienceSuggestionProvider;
import com.tripee.backend.service.admin.UnavailableExperienceSuggestionProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 대표 경험 추천 서비스가 사용할 외부 제공자를 구성함. */
@Configuration
@Profile("postgres")
public class ExperienceSuggestionConfiguration {
  /**
   * 별도 제공자가 등록되지 않은 환경에서는 추천 불가 응답을 담당할 구현체를 제공함.
   *
   * @return 외부 호출 없이 추천 기능이 설정되지 않았음을 알리는 기본 제공자
   */
  @Bean
  @ConditionalOnMissingBean(ExperienceSuggestionProvider.class)
  ExperienceSuggestionProvider experienceSuggestionProvider() {
    // 외부 키가 없는 개발 환경에서도 로그인과 초안 편집은 정상 기동하고 추천 요청 시에만 오류를 반환함.
    return new UnavailableExperienceSuggestionProvider();
  }
}
