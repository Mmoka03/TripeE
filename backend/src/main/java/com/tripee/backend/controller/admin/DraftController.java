package com.tripee.backend.controller.admin;

import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.service.admin.DraftService;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("postgres")
public class DraftController {
  private final DraftService drafts;

  public DraftController(DraftService drafts) {
    this.drafts = drafts;
  }

  @PutMapping("/api/v1/admin/cities/{cityId}/draft")
  public ResponseEntity<JsonNode> replace(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody JsonNode input, Authentication authentication, HttpServletRequest request) {
    return response(drafts.replace(CityId.parse(cityId), Long.parseLong(authentication.getName()), token,
        ifMatch, input, request.getSession(false)));
  }

  @GetMapping("/api/v1/admin/cities/{cityId}/draft")
  public ResponseEntity<JsonNode> find(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, Authentication authentication, HttpServletRequest request) {
    return response(drafts.find(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, request.getSession(false)));
  }

  @PostMapping("/api/v1/admin/cities/{cityId}/draft")
  public ResponseEntity<JsonNode> create(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, Authentication authentication, HttpServletRequest request) {
    Versioned<JsonNode> draft = drafts.create(
        CityId.parse(cityId), Long.parseLong(authentication.getName()), token, request.getSession(false));
    return ResponseEntity.created(URI.create("/api/v1/admin/cities/" + cityId + "/draft"))
        .eTag(draft.version()).body(draft.value());
  }

  @PostMapping("/api/v1/admin/cities/{cityId}/draft/preview")
  public DraftService.Preview preview(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode expected,
      Authentication authentication, HttpServletRequest request) {
    return drafts.preview(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, expected, request.getSession(false));
  }

  @PostMapping("/api/v1/admin/cities/{cityId}/draft/publications")
  public ResponseEntity<JsonNode> publish(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode expected,
      Authentication authentication, HttpServletRequest request) {
    DraftService.Published published = drafts.publish(
        CityId.parse(cityId), Long.parseLong(authentication.getName()), token, expected, request.getSession(false));
    return ResponseEntity.created(URI.create("/api/v1/admin/cities/" + cityId + "/revisions/" + published.revisionId()))
        .body(published.city());
  }

  @PostMapping("/api/v1/admin/cities/{cityId}/draft/safety-reviews")
  public ResponseEntity<JsonNode> reviewSafety(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode input,
      Authentication authentication, HttpServletRequest request) {
    return response(drafts.reviewSafety(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, input, request.getSession(false)));
  }

  @DeleteMapping("/api/v1/admin/cities/{cityId}/draft")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void discard(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      Authentication authentication, HttpServletRequest request) {
    drafts.discard(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, ifMatch, request.getSession(false));
  }

  private static ResponseEntity<JsonNode> response(Versioned<JsonNode> value) {
    return ResponseEntity.ok().eTag(value.version()).body(value.value());
  }
}
