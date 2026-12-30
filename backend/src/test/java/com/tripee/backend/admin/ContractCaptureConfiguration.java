package com.tripee.backend.admin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** API 계약 검증용 출력 경로를 지정했을 때만 MockMvc 요청과 응답을 기록하도록 설정함. */
@TestConfiguration(proxyBeanMethods = false)
class ContractCaptureConfiguration {
  /**
   * HTTP 메서드와 상대 경로, 상태, 주요 헤더와 JSON 응답 본문을 요청당 한 줄씩 파일에 추가함.
   *
   * @param json 응답 JSON을 읽고 계약 검사용 한 줄 기록을 직렬화할 매퍼
   * @return MockMvc에 응답 기록기를 설치하는 설정 객체
   */
  @Bean
  MockMvcBuilderCustomizer captureContractResponses(ObjectMapper json) {
    return builder -> builder.alwaysDo(result -> {
      String output = System.getProperty("tripee.contract.responses");
      if (output == null) return;
      MockHttpServletRequest request = result.getRequest();
      MockHttpServletResponse response = result.getResponse();
      ObjectNode record = json.createObjectNode();
      record.put("method", request.getMethod().toLowerCase(Locale.ROOT));
      record.put("path", request.getRequestURI().substring("/api/v1".length()));
      record.put("status", response.getStatus());
      record.put("contentType", response.getContentType());
      ObjectNode headers = record.putObject("headers");
      for (String name : new String[]{"Cache-Control", "ETag", "Location", "Content-Disposition"}) {
        if (response.getHeader(name) != null) headers.put(name.toLowerCase(Locale.ROOT), response.getHeader(name));
      }
      // 사진처럼 본문이 바이너리인 응답은 상태와 헤더만 기록하고 본문 파싱을 생략함.
      if (response.getContentType() != null && response.getContentType().contains("json")) {
        record.set("body", json.readTree(response.getContentAsByteArray()));
      }
      Files.writeString(Path.of(output), json.writeValueAsString(record) + "\n",
          StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    });
  }
}
