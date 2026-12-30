package com.tripee.backend.repository.admin;

import java.util.List;

/** 사진 파일 정리 대기열에서 실행할 작업과 처리 결과를 관리함. */
public interface PhotoCleanupRepository {
  /** 실행 시각이 된 작업 중 사진과 증빙이 참조하지 않는 파일 키를 조회함. */
  List<String> pending();
  /** 파일 정리가 끝난 키를 대기열에서 제거함. */
  void completed(String key);
  /** 실패 횟수와 재시도 가능 여부에 따라 다음 실행 시각을 조정함. */
  void failed(String key, boolean retryable);
}
