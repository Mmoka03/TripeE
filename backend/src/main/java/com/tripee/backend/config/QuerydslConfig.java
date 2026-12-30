package com.tripee.backend.config;

import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** PostgreSQL 프로필에서 JPA 조회에 사용할 Querydsl 구성 요소를 제공함. */
@Configuration
@Profile("postgres")
public class QuerydslConfig {
  /** Spring이 관리하는 영속성 컨텍스트로 쿼리 팩토리를 구성함. */
  @Bean
  JPAQueryFactory queryFactory(EntityManager entities) {
    return new JPAQueryFactory(entities);
  }
}
