package com.tripee.backend.admin;

import com.tripee.backend.repository.admin.SourceRepository;
import java.time.Instant;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;

/** PostgreSQL에서 JPA로 저장한 출처의 발행 정보와 커서 기반 검색을 검증함. */
@Tag("postgres")
@Tag("repository")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Transactional
class JpaSourcePostgresTest extends com.tripee.backend.PostgresIntegrationTestBase {
  @Autowired SourceRepository sources;

  /** 출처 발행 정보와 기본값을 보존하고 퍼센트와 밑줄을 문자 그대로 검색해 ID 내림차순으로 이어서 조회하는지 확인함. */
  @Test
  void savesAndSearchesLiteralTextInDescendingCursorOrder() {
    SourceRepository.Source first = sources.create("https://example.org/source-one", "자료 100%", null);
    Instant published = Instant.parse("2026-01-02T00:00:00Z");
    SourceRepository.Source second = sources.create(
        "https://example.org/source-two", "자료 100% 둘", "출판사", "GOVERNMENT", "SNS", published);
    assertThat(first.createdAt()).isNotNull();
    assertThat(first.publisherType()).isEqualTo("UNKNOWN");
    assertThat(first.channel()).isEqualTo("UNKNOWN");
    assertThat(first.sourcePublishedAt()).isNull();
    assertThat(sources.find(Long.parseLong(first.id()))).contains(first);
    assertThat(sources.find(Long.parseLong(second.id()))).contains(second);
    assertThat(second.publisherType()).isEqualTo("GOVERNMENT");
    assertThat(second.channel()).isEqualTo("SNS");
    assertThat(second.sourcePublishedAt()).isEqualTo(published);
    assertThat(sources.list(null, "자료 100%", 10)).extracting(SourceRepository.Source::id)
        .containsExactly(second.id(), first.id());
    assertThat(sources.list(Long.parseLong(second.id()), "자료 100%", 10))
        .extracting(SourceRepository.Source::id).containsExactly(first.id());
    assertThat(sources.list(null, "자료 100_", 10)).isEmpty();
  }
}
