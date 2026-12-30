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
  /**
   * Spring이 관리하는 영속성 컨텍스트로 쿼리 팩토리를 구성함.
   *
   * @param entities 현재 트랜잭션에 연결되는 Spring 관리 엔티티 매니저
   * @return 조회 저장소가 타입이 지정된 JPQL을 구성할 때 공유하는 팩토리
   */
  @Bean
  JPAQueryFactory queryFactory(EntityManager entities) {
    // 각 요청의 트랜잭션에 연결되는 영속성 컨텍스트를 주입받아 저장소마다 별도 연결을 만들지 않음.
    return new JPAQueryFactory(entities);
  }
}
