package com.tripee.backend.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.CityModels.City;
import com.tripee.backend.model.admin.CityModels.Country;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.service.admin.AdminCityService;
import com.tripee.backend.service.admin.EditLockService;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Tag("service")
class AdminCityServiceTest {
  private final AdminCityRepository repository = mock(AdminCityRepository.class);
  private final EditLockService locks = mock(EditLockService.class);
  private final JsonMapper json = new JsonMapper();
  private final AdminCityService cities = new AdminCityService(repository, json, locks);

  private City city(String id, String visibility) {
    return new City(id, new Country("1", "JP", "일본", "Japan"),
        visibility, "교토", "Kyoto", null, "1", "0", null);
  }

  @Test
  void rejectsInvalidFiltersBeforeQueryingDatabase() {
    assertThatThrownBy(() -> cities.list(null, 101, null, null)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> cities.list(null, 20, null, "INVALID")).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> cities.list("invalid-cursor", 20, null, null)).isInstanceOf(ApiException.class);
    verifyNoInteractions(repository);
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-1", "01", "abc", "9223372036854775808"})
  void rejectsInvalidCityIdsBeforeLockingOrLookingUp(String id) {
    assertThatThrownBy(() -> cities.find(id))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MALFORMED_REQUEST"));
    assertThatThrownBy(() -> cities.delete(id, "token", null, 1, new MockHttpSession()))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MALFORMED_REQUEST"));
    verifyNoInteractions(repository, locks);
  }

  @Test
  void acceptsMaximumCityId() {
    String id = Long.toString(Long.MAX_VALUE);
    when(repository.find(Long.MAX_VALUE)).thenReturn(city(id, "HIDDEN"));
    assertThat(cities.find(id).value().id()).isEqualTo(id);
  }

  @ParameterizedTest
  @ValueSource(strings = {"*", "W/\"old\"", "\"one\", \"two\"", "\"\"", "\"bad\nvalue\""})
  void deleteRejectsMalformedIfMatchBeforeWriting(String header) {
    var session = new MockHttpSession();
    when(locks.withLease(eq(1L), eq(1L), eq("token"), eq(session), any()))
        .thenAnswer(call -> ((Supplier<?>) call.getArgument(4)).get());
    when(repository.find(1)).thenReturn(city("1", "HIDDEN"));
    assertThatThrownBy(() -> cities.delete("1", "token", header, 1, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MALFORMED_REQUEST"));
    verify(repository, never()).delete(anyLong(), anyLong());
  }

  @Test
  void creationValidatesInputBoundariesBeforeWriting() {
    JsonNode base = json.readTree("""
        {"countryId":"1","nameKo":"교토","nameEn":"Kyoto","coordinates":{"latitude":90,"longitude":-180},"tagline":"여행"}
        """);
    when(repository.create(anyLong(), anyLong(), any(), any(), any(), any(), any()))
        .thenReturn(new AdminCityRepository.CreatedCityIds(2, 3));
    when(repository.find(2)).thenReturn(city("2", "HIDDEN"));
    AdminCityService.Created created = cities.create(base, 1);
    assertThat(created.city().id()).isEqualTo("2");
    assertThat(created.draftRevisionId()).isEqualTo("3");
    ObjectNode bad = ((ObjectNode) base).deepCopy();
    bad.putObject("coordinates").put("latitude", 90.0001).put("longitude", 0);
    assertThatThrownBy(() -> cities.create(bad, 1)).isInstanceOfSatisfying(ApiException.class,
        e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    bad.put("countryId", "9223372036854775808");
    assertThatThrownBy(() -> cities.create(bad, 1)).isInstanceOf(ApiException.class);
    bad.put("countryId", "1");
    bad.put("nameKo", " ");
    assertThatThrownBy(() -> cities.create(bad, 1)).isInstanceOf(ApiException.class);
    verify(repository, times(1)).create(anyLong(), anyLong(), any(), any(), any(), any(), any());
  }

  @SuppressWarnings("unchecked")
  @Test
  void visibilityAndDeletionRequireMatchingVersionAndDisplayableRevision() {
    MockHttpSession session = new MockHttpSession();
    when(locks.withLease(eq(1L), eq(1L), eq("token"), eq(session), any()))
        .thenAnswer(call -> ((Supplier<Object>) call.getArgument(4)).get());
    when(repository.find(1)).thenReturn(city("1", "HIDDEN"));
    String etag = cities.find("1").version();
    assertThatThrownBy(() -> cities.changeVisibility("1", "PUBLIC", "token", etag, 1, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    assertThatThrownBy(() -> cities.changeVisibility("1", "PREPARING", "token", null, 1, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PRECONDITION_REQUIRED"));
    assertThatThrownBy(() -> cities.changeVisibility("1", "PREPARING", "token", "bad", 1, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MALFORMED_REQUEST"));
    assertThatThrownBy(() -> cities.changeVisibility("1", "PREPARING", "token", "\"stale\"", 1, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("RESOURCE_VERSION_MISMATCH"));
    assertThatThrownBy(() -> cities.changeVisibility("1", "PREPARING", "token", etag, 1, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PREPARING_REQUIRES_REVISION"));
    when(repository.hasDisplayableRevision(1)).thenReturn(true);
    cities.changeVisibility("1", "PREPARING", "token", etag, 1, session);
    verify(repository).changeVisibility(eq(1L), eq(1L), eq("PREPARING"), any());
    assertThatThrownBy(() -> cities.delete("1", "token", "\"stale\"", 1, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("RESOURCE_VERSION_MISMATCH"));
    assertThatThrownBy(() -> cities.delete("1", "token", null, 1, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PRECONDITION_REQUIRED"));
    assertThatThrownBy(() -> cities.delete("1", "token", "invalid", 1, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MALFORMED_REQUEST"));
    cities.changeVisibility("1", "HIDDEN", "token", etag, 1, session);
    verify(repository, never()).changeVisibility(eq(1L), eq(1L), eq("HIDDEN"), any());
    cities.delete("1", "token", etag, 1, session);
    verify(repository).delete(1, 1);
  }

  @Test
  void cursorCannotBeReusedWithDifferentSearchConditions() {
    when(repository.list(null, "HIDDEN", "교토", 1)).thenReturn(List.of(city("3", "HIDDEN"), city("2", "HIDDEN")));
    AdminCityService.Page page = cities.list(null, 1, " 교토 ", "HIDDEN");
    assertThat(page.items()).hasSize(1);
    // 이전에 발급한 커서와 호환되어야 함. {"before":3,"query":"교토","visibility":"HIDDEN"}
    assertThat(page.nextCursor()).isEqualTo("eyJiZWZvcmUiOjMsInF1ZXJ5Ijoi6rWQ7YagIiwidmlzaWJpbGl0eSI6IkhJRERFTiJ9");
    when(repository.list(3L, "HIDDEN", "교토", 1)).thenReturn(List.of(city("2", "HIDDEN")));
    AdminCityService.Page last = cities.list(page.nextCursor(), 1, "교토", "HIDDEN");
    assertThat(last.items()).containsExactly(city("2", "HIDDEN"));
    assertThat(last.nextCursor()).isNull();
    assertThatThrownBy(() -> cities.list(page.nextCursor(), 1, "오사카", "HIDDEN"))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_QUERY"));
    assertThatThrownBy(() -> cities.list(page.nextCursor(), 1, "교토", "PUBLIC"))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_QUERY"));
    assertThatThrownBy(() -> cities.list(null, 0, null, null)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> cities.list(null, 1, "가".repeat(101), null)).isInstanceOf(ApiException.class);
  }

  @Test
  void rejectsMalformedCityCreationAndInvalidCoordinateEdges() {
    ObjectNode input = json.createObjectNode().put("countryId", "1").putNull("nameKo").putNull("nameEn")
        .putNull("coordinates").putNull("tagline");
    input.put("countryId", "0");
    assertThatThrownBy(() -> cities.create(input, 1)).isInstanceOf(ApiException.class);
    input.put("countryId", "1").putObject("coordinates").put("latitude", 0);
    assertThatThrownBy(() -> cities.create(input, 1)).isInstanceOf(ApiException.class);
    input.putObject("coordinates").put("latitude", -90.001).put("longitude", 0);
    assertThatThrownBy(() -> cities.create(input, 1)).isInstanceOf(ApiException.class);
    input.putObject("coordinates").put("latitude", 0).put("longitude", 180.001);
    assertThatThrownBy(() -> cities.create(input, 1)).isInstanceOf(ApiException.class);
    input.putObject("coordinates").put("latitude", 0).put("longitude", -180.001);
    assertThatThrownBy(() -> cities.create(input, 1)).isInstanceOf(ApiException.class);
    input.putNull("coordinates").put("nameEn", "x".repeat(151));
    assertThatThrownBy(() -> cities.create(input, 1)).isInstanceOf(ApiException.class);
    input.putNull("nameEn").remove("tagline");
    assertThatThrownBy(() -> cities.create(input, 1)).isInstanceOf(ApiException.class);
    verifyNoInteractions(repository);
  }
}
