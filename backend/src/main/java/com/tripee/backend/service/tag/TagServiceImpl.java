package com.tripee.backend.service.tag;

import com.tripee.backend.repository.tag.TagRepository;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 저장소의 활성 태그 조회 결과를 공개 API에 전달함. */
@Service
@Profile("postgres")
public class TagServiceImpl implements TagService {
  private final TagRepository tags;

  /**
   * 태그 공개 여부를 조회할 저장소를 연결함.
   *
   * @param tags 활성 항목을 선별하는 태그 저장소
   */
  public TagServiceImpl(TagRepository tags) {
    this.tags = tags;
  }

  /**
   * 공개 목록에 비활성 태그가 노출되지 않도록 활성 태그만 조회함.
   *
   * @return 활성 태그의 ID, 코드와 한국어·영어 표시명을 담은 목록
   */
  public List<TagRepository.PublicTag> listActive() {
    return tags.listActive();
  }
}
