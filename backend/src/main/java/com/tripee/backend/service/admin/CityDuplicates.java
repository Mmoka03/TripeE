package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.CityModels.Coordinates;
import com.tripee.backend.model.admin.CityModels.Duplicate;
import com.tripee.backend.repository.admin.AdminCityRepository.CurrentRevision;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

final class CityDuplicates {
  private static final Pattern SPACES = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

  private CityDuplicates() {}

  private static String normalize(String name) {
    if (name == null) return "";
    String normalized = Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    return SPACES.matcher(normalized).replaceAll("");
  }

  static List<Duplicate> match(List<CurrentRevision> revisions, String nameKo, String nameEn, Coordinates point) {
    Set<String> names = new HashSet<>();
    names.add(normalize(nameKo));
    names.add(normalize(nameEn));
    names.remove("");
    var matches = new LinkedHashMap<Long, Duplicate>();
    for (var revision : revisions) {
      boolean name = names.contains(normalize(revision.nameKo())) || names.contains(normalize(revision.nameEn()));
      Coordinates location = Coordinates.stored(revision.latitude(), revision.longitude());
      boolean coordinates = point != null && point.equals(location);
      if (!name && !coordinates) continue;
      var candidate = new Duplicate(Long.toString(revision.cityId()), revision.nameKo(), revision.nameEn(),
          revision.visibility(), location, name, coordinates);
      // 한 버전에서 동시에 일치해야 중복임. 초안의 이름과 게시본의 좌표를 합치지 않음.
      matches.merge(revision.cityId(), candidate, (a, b) -> rank(a) >= rank(b) ? a : b);
    }
    return List.copyOf(matches.values());
  }

  private static int rank(Duplicate candidate) {
    return (candidate.nameMatch() ? 2 : 0) + (candidate.coordinateMatch() ? 1 : 0);
  }

  static void requireConfirmation(List<Duplicate> matches, Coordinates point, Set<String> confirmed) {
    Set<String> ids = new HashSet<>();
    for (var candidate : matches) {
      if (candidate.nameMatch() && candidate.coordinateMatch()) {
        throw new ApiException(HttpStatus.CONFLICT, "CITY_DUPLICATE", "같은 이름과 좌표로 등록된 도시가 있어요.");
      }
      if (candidate.nameMatch() && point == null) {
        throw new ApiException(HttpStatus.CONFLICT, "CITY_COORDINATES_REQUIRED", "같은 이름의 도시가 있어 좌표가 필요해요.");
      }
      ids.add(candidate.id());
    }
    if (!ids.equals(confirmed)) {
      throw new ApiException(HttpStatus.CONFLICT, "CITY_CONFIRM_REQUIRED", "등록된 도시 후보를 다시 확인해 주세요.");
    }
  }
}
