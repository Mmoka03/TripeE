package com.tripee.backend.controller.tag;

import com.tripee.backend.repository.tag.TagRepository;
import com.tripee.backend.service.tag.TagService;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 공개 콘텐츠에 사용할 태그의 기준 정보를 제공함. */
@RestController
@Profile("postgres")
public class TagController {
  private final TagService tags;

  /**
   * 공개 콘텐츠의 태그를 언어별로 표시할 수 있도록 태그 사전 조회를 연결함.
   *
   * @param tags 공개할 활성 태그를 조회하는 서비스
   */
  public TagController(TagService tags) {
    this.tags = tags;
  }

  /**
   * 공개 콘텐츠의 태그 코드와 한국어·영어 표시명을 확인할 수 있도록 활성 태그 사전을 제공함.
   *
   * @return 태그 ID, 코드, 한영 표시명과 활성 상태를 담은 공개 사전
   * @see "docs/backend/openapi-v1.json · listPublicTags"
   */
  @GetMapping("/api/v1/tags")
  public TagList list() {
    return new TagList(tags.listActive());
  }

  /**
   * 공개 태그 사전을 목록 응답 형식으로 전달함.
   *
   * @param items 활성 태그의 기준 정보. 활성 태그가 없으면 빈 목록
   */
  public record TagList(List<TagRepository.PublicTag> items) {}
}
