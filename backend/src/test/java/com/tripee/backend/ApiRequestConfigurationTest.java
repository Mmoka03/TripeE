package com.tripee.backend;

import org.junit.jupiter.api.Tag;

import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 요청 본문의 필드 바인딩과 쿼리 매개변수 검증에서 공통 오류 응답 형식을 확인함. */
@WebMvcTest(ApiRequestConfigurationTest.RequestController.class)
@Import(ApiRequestConfigurationTest.RequestController.class)
@Tag("controller")
class ApiRequestConfigurationTest {
  @Autowired MockMvc mvc;

  /** 입력 모델에 선언한 한국어 이름을 JSON 본문에서 읽어 같은 값으로 응답하는지 확인함. */
  @Test
  void acceptsDocumentedFields() throws Exception {
    mvc.perform(post("/test/request").contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"nameKo": "교토"}
                """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.nameKo").value("교토"));
  }

  /** 입력 모델에 없는 게시 시각을 보내면 상태 코드 400과 함께 문제 상세 JSON을 반환하는지 확인함. */
  @Test
  void rejectsUnknownFieldsAsProblemJson() throws Exception {
    mvc.perform(post("/test/request").contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"nameKo": "교토", "publishedAt": "2026-11-18T01:00:00Z"}
                """))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(400));
  }

  /** 검색어 매개변수에 빈 문자열을 보내면 길이 검증에서 거절되는지 확인함. */
  @Test
  void rejectsEmptyQueryParameters() throws Exception {
    mvc.perform(get("/test/request").param("q", ""))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
  }

  /** 공통 요청 설정을 검증하기 위해 이름을 그대로 반환하는 경로와 검색어 길이를 제한한 경로를 제공함. */
  @TestComponent
  @RestController
  static class RequestController {
    /**
     * 요청에 허용된 필드만 선언해 알 수 없는 JSON 키가 거부되는지 확인하는 입력 모델임.
     *
     * @param nameKo 한국어 도시 이름
     */
    record Input(String nameKo) {}

    /**
     * JSON 역직렬화 결과를 그대로 응답해 입력 필드 처리 여부를 확인함.
     *
     * @param input 본문에서 읽은 도시 이름
     * @return 요청과 같은 이름을 가진 응답 객체
     */
    @PostMapping("/test/request")
    Input echo(@RequestBody Input input) {
      return input;
    }

    /**
     * 검색어의 길이 제한이 요청 바인딩 시 적용되는지 확인함.
     *
     * @param query 길이가 1~100자인 검색어
     * @return 길이 검사를 통과한 원문
     */
    @GetMapping("/test/request")
    String search(@RequestParam("q") @Size(min = 1, max = 100) String query) {
      return query;
    }
  }
}
