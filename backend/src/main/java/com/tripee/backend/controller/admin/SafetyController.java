package com.tripee.backend.controller.admin;

import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.service.admin.SafetyService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("postgres")
public class SafetyController {
  private final SafetyService safety;

  public SafetyController(SafetyService safety) {
    this.safety = safety;
  }

  @GetMapping("/api/v1/admin/cities/{cityId}/safety")
  public ResponseEntity<JsonNode> current(@PathVariable String cityId) {
    return response(safety.current(CityId.parse(cityId)));
  }

  @PutMapping("/api/v1/admin/cities/{cityId}/safety")
  public ResponseEntity<JsonNode> publish(@PathVariable String cityId,
      @RequestHeader(value="If-Match", required=false) String ifMatch, @RequestBody JsonNode input,
      Authentication authentication, HttpServletRequest request) {
    return response(safety.publish(CityId.parse(cityId), Long.parseLong(authentication.getName()), ifMatch, input, request.getSession(false)));
  }

  private static ResponseEntity<JsonNode> response(Versioned<JsonNode> value) {
    return ResponseEntity.ok().eTag(value.version()).body(value.value());
  }
}
