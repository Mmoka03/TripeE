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

  public SafetySourceCheckController(SafetySourceCheckRepository checks) {
    this.checks = checks;
  }

  public record CheckList(List<Pending> items) {}

  /** 처리가 끝나지 않은 출처 점검 결과를 목록으로 반환함. */
  @GetMapping("/api/v1/admin/safety-source-checks")
  public CheckList pending() {
    return new CheckList(checks.pending());
  }
}
