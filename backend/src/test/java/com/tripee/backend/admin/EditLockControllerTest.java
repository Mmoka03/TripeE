package com.tripee.backend.admin;

import com.tripee.backend.controller.admin.EditLockController;
import com.tripee.backend.service.admin.EditLockService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Tag("controller")
@WebMvcTest({EditLockController.class, com.tripee.backend.controller.admin.CsrfController.class})
@ActiveProfiles("postgres")
class EditLockControllerTest {
  @Autowired MockMvc mvc;
  @MockitoBean EditLockService locks;
  @Autowired tools.jackson.databind.ObjectMapper json;

  @Test
  void anonymousUserCannotInspectLocks() throws Exception {
    mvc.perform(get("/api/v1/admin/cities/1/edit-lock"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
    verifyNoInteractions(locks);
  }

  @Test
  void resumptionRequiresAuthenticationCsrfAndBothEditorIds() throws Exception {
    String path = "/api/v1/admin/cities/1/edit-lock/resumptions";
    String body = "{\"expectedEditorInstanceId\":\"a02e4914-4896-48b5-ac85-33758c4b6c32\",\"editorInstanceId\":\"f1054aa7-1f05-4b2b-9a88-0355a2836a93\"}";
    var csrfResult = mvc.perform(get("/api/v1/admin/csrf")).andExpect(status().isOk()).andReturn();
    var session = (org.springframework.mock.web.MockHttpSession) csrfResult.getRequest().getSession(false);
    String token = json.readTree(csrfResult.getResponse().getContentAsByteArray()).get("token").asString();
    mvc.perform(post(path).session(session).header("X-CSRF-TOKEN", token).contentType("application/json").content(body))
        .andExpect(status().isUnauthorized());
    var context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
    context.setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
        "7", null, java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))));
    session.setAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
    mvc.perform(post(path).session(session).contentType("application/json").content(body))
        .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
    mvc.perform(post(path).session(session).header("X-CSRF-TOKEN", token).contentType("application/json").content("{}"))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(locks);
  }
}
