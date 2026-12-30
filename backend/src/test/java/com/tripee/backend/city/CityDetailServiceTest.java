package com.tripee.backend.city;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.city.CityDetailRepository;
import com.tripee.backend.service.city.CityDetailService;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 도시 공개 상태에 따라 상세 응답의 필수 항목을 적용하는 조건을 검증함. */
@Tag("service")
class CityDetailServiceTest {
  private final CityDetailRepository repository = mock(CityDetailRepository.class);
  private final CityDetailService service = new CityDetailService(repository);
  private final JsonMapper json = new JsonMapper();

  /** 준비 중인 도시의 안내 문구는 그대로 전달하고 조회 결과가 없는 도시는 빈 결과로 유지하는지 확인함. */
  @Test
  void allowsPreparingCitiesAndPassesThroughMissingCities() {
    JsonNode preparing = json.readTree("{\"visibility\":\"PREPARING\",\"message\":\"준비 중\"}");
    when(repository.find(1)).thenReturn(Optional.of(preparing));
    when(repository.find(2)).thenReturn(Optional.empty());

    assertThat(service.find(1)).contains(preparing);
    assertThat(service.find(2)).isEmpty();
  }

  /** 공개 도시의 필수 콘텐츠 목록이 비어 있으면 상세 응답을 거절하는지 확인함. */
  @Test
  void rejectsPublishedCityWithoutRequiredSections() {
    JsonNode incomplete = json.readTree("""
        {"visibility":"PUBLIC","photos":[],"experiences":[],"visitPeriods":[],
         "arrival":[],"localTransport":[],"considerations":[]}
        """);
    when(repository.find(1)).thenReturn(Optional.of(incomplete));

    assertThatThrownBy(() -> service.find(1)).isInstanceOf(ApiException.class);
  }
}
