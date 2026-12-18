package com.tripee.backend.controller.admin;

import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.service.admin.CountrySafetyService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("postgres")
@RequestMapping("/api/v1/admin/countries/JP/safety")
public class CountrySafetyController {
  private final CountrySafetyService service;

  public CountrySafetyController(CountrySafetyService service) {
    this.service = service;
  }

  @GetMapping
  public ResponseEntity<JsonNode> current() {
    return response(service.current());
  }

  @GetMapping("/revisions/{revisionId}")
  public JsonNode revision(@PathVariable long revisionId) {
    return service.revision(revisionId);
  }

  @PutMapping
  public ResponseEntity<JsonNode> publish(@RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody JsonNode input, Authentication authentication, HttpServletRequest request) {
    return response(service.publish(Long.parseLong(authentication.getName()), request.getSession(false), ifMatch, input));
  }

  private static ResponseEntity<JsonNode> response(Versioned<JsonNode> result) {
    return ResponseEntity.ok().eTag(result.version()).body(result.value());
  }
}
