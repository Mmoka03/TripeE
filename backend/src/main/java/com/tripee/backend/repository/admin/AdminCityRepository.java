package com.tripee.backend.repository.admin;

import com.tripee.backend.model.admin.CityModels.City;
import java.math.BigDecimal;
import java.util.List;

public interface AdminCityRepository {
  record CreatedCityIds(long cityId, long draftRevisionId) {}
  record CurrentRevision(long cityId, String nameKo, String nameEn, String visibility,
                         BigDecimal latitude, BigDecimal longitude) {}

  void requireCountry(long countryId, boolean forUpdate);
  List<CurrentRevision> currentRevisions(long countryId);

  CreatedCityIds create(
      long countryId, long actorId, String nameKo, String nameEn, String tagline,
      BigDecimal latitude, BigDecimal longitude);

  /** 다음 페이지 존재 여부를 판단할 수 있도록 최대 pageSize + 1건을 반환함. */
  List<City> list(Long before, String state, String query, int pageSize);
  City find(long id);
  boolean hasDisplayableRevision(long cityId);
  void changeVisibility(long cityId, long actorId, String visibility, City before);
  void delete(long cityId, long actorId);
}
