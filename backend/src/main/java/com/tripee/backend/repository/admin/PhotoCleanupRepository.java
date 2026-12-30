package com.tripee.backend.repository.admin;

import java.util.List;

/** 사진 파일 정리 대기열에서 실행할 작업과 처리 결과를 관리함. */
public interface PhotoCleanupRepository {
  /**
   * 실행 시각이 된 작업 중 사진과 증빙이 참조하지 않는 파일 키를 조회함.
   *
   * @return 실행 예정 시각이 빠른 삭제 후보의 저장 키 목록. 대상이 없으면 빈 목록
   */
  List<String> pending();
  /**
   * 파일 정리가 끝난 키를 대기열에서 제거함.
   *
   * @param key 파일 삭제 작업을 식별하는 저장소 상대 키
   */
  void completed(String key);
  /**
   * 실패 횟수와 재시도 가능 여부에 따라 다음 실행 시각을 조정함.
   *
   * @param key 파일 삭제 작업을 식별하는 저장소 상대 키
   * @param retryable 일시적 실패로 다시 시도할 수 있으면 참
   */
  void failed(String key, boolean retryable);
}
