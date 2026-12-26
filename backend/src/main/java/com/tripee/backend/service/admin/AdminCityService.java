package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.model.admin.CityModels.City;
import com.tripee.backend.model.admin.CityModels.Coordinates;
import com.tripee.backend.model.admin.CityModels.Duplicate;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import jakarta.servlet.http.HttpSession;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@Profile("postgres")
public class AdminCityService {
  private final AdminCityRepository cities;
  private final CursorCodec cursors;
  private final EditLockService locks;

  public AdminCityService(AdminCityRepository cities, ObjectMapper json, EditLockService locks) {
    this.cities = cities;
    this.cursors = new CursorCodec(json);
    this.locks = locks;
  }

  public Versioned<City> changeVisibility(String cityId, String visibility, String token, String ifMatch,
                                          long actorId, HttpSession session) {
    if (visibility == null || !List.of("HIDDEN", "PREPARING").contains(visibility)) {
      throw ApiException.validation("/visibility", "변경할 도시 상태를 확인해 주세요.");
    }
    long id = CityId.parse(cityId);
    return locks.withLease(id, actorId, token, session, () -> {
      City before = requireMatchingCity(id, ifMatch);
      if ("PREPARING".equals(visibility) && !cities.hasDisplayableRevision(id)) {
        throw new ApiException(HttpStatus.CONFLICT, "PREPARING_REQUIRES_REVISION", "이름과 좌표가 필요합니다.");
      }
      if (!visibility.equals(before.visibility())) cities.changeVisibility(id, actorId, visibility, before);
      return findById(id);
    });
  }

  public void delete(String cityId, String token, String ifMatch, long actorId,
                     HttpSession session) {
    long id = CityId.parse(cityId);
    locks.withLease(id, actorId, token, session, () -> {
      requireMatchingCity(id, ifMatch);
      cities.delete(id, actorId);
      locks.forgetAfterCommit(id, session);
      return null;
    });
  }

  @Transactional(readOnly = true)
  public Duplicates duplicates(JsonNode input) {
    return new Duplicates(candidates(parseCreation(input, false), false));
  }

  @Transactional
  public Created create(JsonNode input, long actorId) {
    Creation request = parseCreation(input, true);
    // 국가 행을 먼저 잠그고 다음 SELECT에서 앞선 생성 트랜잭션의 커밋 결과까지 확인함.
    var matches = candidates(request, true);
    CityDuplicates.requireConfirmation(matches, request.coordinates(), request.confirmedCityIds());
    var created = cities.create(request.countryId(), actorId, request.nameKo(), request.nameEn(), request.tagline(),
        request.coordinates() == null ? null : request.coordinates().latitude(),
        request.coordinates() == null ? null : request.coordinates().longitude());
    return new Created(cities.find(created.cityId()), Long.toString(created.draftRevisionId()));
  }

  private List<Duplicate> candidates(Creation request, boolean forUpdate) {
    cities.requireCountry(request.countryId(), forUpdate);
    return CityDuplicates.match(cities.currentRevisions(request.countryId()),
        request.nameKo(), request.nameEn(), request.coordinates());
  }

  private static Creation parseCreation(JsonNode input, boolean allowConfirmation) {
    var fields = Set.of("countryId", "nameKo", "nameEn", "coordinates", "tagline");
    boolean confirmed = allowConfirmation && input.has("confirmedCityIds");
    if (!input.isObject() || input.size() != fields.size() + (confirmed ? 1 : 0)
        || fields.stream().anyMatch(field -> !input.has(field))
        || !input.get("countryId").isString()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "도시 입력을 확인해 주세요.");
    }
    long countryId;
    try {
      String value = input.get("countryId").asString();
      if (!value.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
      countryId = Long.parseLong(value);
    } catch (NumberFormatException invalid) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "국가 ID를 확인해 주세요.");
    }
    String nameKo = optionalText(input.get("nameKo"), 150, "/nameKo");
    String nameEn = optionalText(input.get("nameEn"), 150, "/nameEn");
    String tagline = optionalText(input.get("tagline"), 200, "/tagline");
    BigDecimal latitude = null;
    BigDecimal longitude = null;
    var coordinates = input.get("coordinates");
    if (!coordinates.isNull()) {
      if (!coordinates.isObject() || coordinates.size() != 2 || !coordinates.has("latitude")
          || !coordinates.has("longitude") || !coordinates.get("latitude").isNumber()
          || !coordinates.get("longitude").isNumber()) {
        throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "좌표를 확인해 주세요.");
      }
      latitude = coordinates.get("latitude").decimalValue();
      longitude = coordinates.get("longitude").decimalValue();
      if (latitude.compareTo(BigDecimal.valueOf(-90)) < 0 || latitude.compareTo(BigDecimal.valueOf(90)) > 0
          || longitude.compareTo(BigDecimal.valueOf(-180)) < 0 || longitude.compareTo(BigDecimal.valueOf(180)) > 0) {
        throw ApiException.validation(latitude.abs().compareTo(BigDecimal.valueOf(90)) > 0
            ? "/coordinates/latitude" : "/coordinates/longitude", "좌표 범위를 확인해 주세요.");
      }
    }
    Set<String> confirmedIds = new HashSet<>();
    if (confirmed) {
      JsonNode ids = input.get("confirmedCityIds");
      if (!ids.isArray()) throw invalidConfirmation();
      for (JsonNode id : ids) {
        if (!id.isString() || !confirmedIds.add(id.asString())) throw invalidConfirmation();
        CityId.parse(id.asString());
      }
    }
    return new Creation(countryId, nameKo, nameEn, tagline, Coordinates.stored(latitude, longitude), confirmedIds);
  }

  private static ApiException invalidConfirmation() {
    return new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "확인한 도시 ID 목록을 확인해 주세요.");
  }

  private static String optionalText(JsonNode value, int maxLength, String path) {
    if (value.isNull()) return null;
    if (!value.isString() || value.asString().isBlank()
        || value.asString().codePointCount(0, value.asString().length()) > maxLength) {
      throw ApiException.validation(path, "입력 값을 확인해 주세요.");
    }
    return value.asString();
  }

  public Page list(String cursor, int limit, String q, String visibility) {
    if (limit < 1 || limit > 100 || (q != null && q.codePointCount(0, q.length()) > 100)
        || (visibility != null && !List.of("HIDDEN", "PREPARING", "PUBLIC").contains(visibility))) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "조회 조건을 확인해 주세요.");
    }
    String query = q == null ? "" : q.strip();
    String state = visibility == null ? "" : visibility;
    Long before = null;
    if (cursor != null) {
      try {
        Cursor decoded = cursors.decode(cursor, Cursor.class);
        if (!decoded.query().equals(query) || !decoded.visibility().equals(state) || decoded.before() <= 0) {
          throw new IllegalArgumentException();
        }
        before = decoded.before();
      } catch (RuntimeException invalid) {
        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "커서를 확인해 주세요.");
      }
    }
    var results = cities.list(before, state, query, limit);
    boolean hasNext = results.size() > limit;
    var items = hasNext ? results.subList(0, limit) : results;
    String next = hasNext
        ? cursors.encode(new Cursor(Long.parseLong(items.getLast().id()), query, state))
        : null;
    return new Page(items, next);
  }

  public Versioned<City> find(String cityId) {
    return findById(CityId.parse(cityId));
  }

  private City requireMatchingCity(long id, String ifMatch) {
    Versioned<City> current = findById(id);
    String supplied = IfMatch.requireStrong(ifMatch);
    if (!current.version().equals(supplied)) {
      throw new ApiException(HttpStatus.PRECONDITION_FAILED,
          "RESOURCE_VERSION_MISMATCH", "도시 상태가 변경되었습니다.");
    }
    return current.value();
  }

  private Versioned<City> findById(long id) {
    City city = cities.find(id);
    try {
      String validator = city.toString();
      String etag = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(validator.getBytes(StandardCharsets.UTF_8)));
      return new Versioned<>(city, "\"" + etag + "\"");
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  public record Page(List<City> items, String nextCursor) {}
  public record Cursor(long before, String query, String visibility) {}
  public record Created(City city, String draftRevisionId) {}
  public record Duplicates(List<Duplicate> items) {}
  private record Creation(long countryId, String nameKo, String nameEn, String tagline,
                          Coordinates coordinates, Set<String> confirmedCityIds) {}
}
