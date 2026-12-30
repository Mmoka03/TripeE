package com.tripee.backend.controller.tag;

import com.tripee.backend.repository.tag.TagRepository;
import com.tripee.backend.service.tag.TagService;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 공개 화면에서 필터로 사용할 수 있는 태그를 제공함. */
@RestController
@Profile("postgres")
public class TagController {
  private final TagService tags;

  public TagController(TagService tags) {
    this.tags = tags;
  }

  /** 활성 태그만 목록에 담아 반환함. */
  @GetMapping("/api/v1/tags")
  public TagList list() {
    return new TagList(tags.listActive());
  }

  public record TagList(List<TagRepository.PublicTag> items) {}
}
