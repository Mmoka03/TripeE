package com.tripee.backend.model.admin;

import com.tripee.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;

public final class CityId {
  private CityId() {}

  public static long parse(String value) {
    try {
      if (!value.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
      return Long.parseLong(value);
    } catch (NumberFormatException invalid) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "도시 ID를 확인해 주세요.");
    }
  }
}
