package com.tripee.backend.controller.admin;

import com.tripee.backend.repository.admin.SafetySourceCheckRepository;
import com.tripee.backend.repository.admin.SafetySourceCheckRepository.Pending;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 안전정보 출처 점검 결과 중 관리자가 확인할 항목을 제공함. */
@RestController
@Profile("postgres")
public class SafetySourceCheckController {
  private final SafetySourceCheckRepository checks;

  /**
   * 관리자가 재확인할 원문을 찾을 수 있도록 점검 결과 조회를 연결함.
   *
   * @param checks 원문 점검 기록을 현재 게시된 안전정보의 출처와 대조하는 저장소
   */
  public SafetySourceCheckController(SafetySourceCheckRepository checks) {
    this.checks = checks;
  }

  /**
   * 관리자가 확인할 원문 점검 결과를 목록 형식으로 전달함.
   *
   * @param items 출처별 재검토 사유와 시각, 영향받는 도시 또는 국가 목록
   */
  public record CheckList(List<Pending> items) {}

  /**
   * 관리자가 다시 확인할 원문을 찾을 수 있도록 점검 실패, 내용 변경, 유효 기간 경과 사유를 도시·국가별로 조회함.
   * 목록을 확인하는 것만으로 안전정보가 수정되거나 게시되지는 않음.
   *
   * @return 재검토 사유가 있는 출처와 대상 도시·국가. 확인할 항목이 없으면 빈 목록
   * @see "docs/backend/openapi-v1.json · listSafetySourceChecks"
   */
  @GetMapping("/api/v1/admin/safety-source-checks")
  public CheckList pending() {
    return new CheckList(checks.pending());
  }
}
