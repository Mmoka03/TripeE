package com.tripee.backend.tag;

import com.tripee.backend.controller.tag.*;
import com.tripee.backend.repository.tag.*;


import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/** 임시 태그 테이블에서 공개 사전의 활성 조건과 정렬 순서를 검증함. */
@Tag("postgres")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
@Tag("repository")
class TagPostgresTest extends com.tripee.backend.PostgresIntegrationTestBase {
  @Autowired TagRepository tags;

  /** 등록 순서와 무관하게 비활성 태그를 제외하고 활성 태그를 ID 오름차순으로 조회하는지 확인함. */
  @Test
  @Sql(statements = {
      "CREATE TEMP TABLE tag AS SELECT id, code, label_ko, label_en, is_active FROM tripee.tag WITH NO DATA",
      """
      INSERT INTO pg_temp.tag VALUES
      (3, 'NATURE', '자연', 'Nature', true), (2, 'OLD', '폐기', 'Old', false), (1, 'ART', '예술', 'Art', true);
      """
  })
  void excludesInactiveTagsAndReturnsActiveTagsInStableOrder() {
    assertThat(tags.listActive()).extracting(TagRepository.PublicTag::code)
        .containsExactly("ART", "NATURE");
  }
}
