package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.model.admin.CityModels.City;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import jakarta.servlet.http.HttpSession;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 도시와 최초 초안을 등록하고 편집권과 버전 검사를 거쳐 공개 상태 변경 및 삭제를 처리함. */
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

  /** 준비 중으로 전환할 때 표시할 버전이 있는지 확인하고 실제 상태가 달라질 때만 변경을 기록함. */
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

  /** 도시와 감사 이력 변경을 같은 트랜잭션에서 처리하고 커밋이 끝난 뒤 세션의 편집권을 정리함. */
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

  /** 필수 키와 국가 ID, 이름과 좌표 등의 입력 범위를 검사하고 도시와 첫 초안을 하나의 트랜잭션으로 만듦. */
  @Transactional
  public Created create(JsonNode input, long actorId) {
    Set<String> fields = Set.of("countryId", "nameKo", "nameEn", "coordinates", "tagline");
    if (!input.isObject() || input.size() != fields.size()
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
    JsonNode coordinates = input.get("coordinates");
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
    AdminCityRepository.CreatedCityIds created = cities.create(
        countryId, actorId, nameKo, nameEn, tagline, latitude, longitude);
    City city = findById(created.cityId()).value();
    return new Created(city, Long.toString(created.draftRevisionId()));
  }

  /** 값이 있으면 공백 문자열을 거부하고 유니코드 코드 포인트 단위로 길이를 검사함. */
  private static String optionalText(JsonNode value, int maxLength, String path) {
    if (value.isNull()) return null;
    if (!value.isString() || value.asString().isBlank()
        || value.asString().codePointCount(0, value.asString().length()) > maxLength) {
      throw ApiException.validation(path, "입력 값을 확인해 주세요.");
    }
    return value.asString();
  }

  /** 검색어와 공개 상태가 같은 커서만 허용하고 다음 결과가 있으면 마지막 도시 ID를 커서에 담음. */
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
    List<City> results = cities.list(before, state, query, limit);
    boolean hasNext = results.size() > limit;
    List<City> items = hasNext ? results.subList(0, limit) : results;
    String next = hasNext
        ? cursors.encode(new Cursor(Long.parseLong(items.getLast().id()), query, state))
        : null;
    return new Page(items, next);
  }

  /** 도시 ID를 검증하고 관리자용 도시 정보와 조건부 요청에 쓸 버전을 조회함. */
  public Versioned<City> find(String cityId) {
    return findById(CityId.parse(cityId));
  }

  /** 강한 ETag가 현재 도시 버전과 일치할 때만 변경 전 상태를 반환함. */
  private City requireMatchingCity(long id, String ifMatch) {
    Versioned<City> current = findById(id);
    String supplied = IfMatch.requireStrong(ifMatch);
    if (!current.version().equals(supplied)) {
      throw new ApiException(HttpStatus.PRECONDITION_FAILED,
          "RESOURCE_VERSION_MISMATCH", "도시 상태가 변경되었습니다.");
    }
    return current.value();
  }

  /** 초안과 게시본의 버전을 포함한 도시 정보로부터 ETag를 생성함. */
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
}
