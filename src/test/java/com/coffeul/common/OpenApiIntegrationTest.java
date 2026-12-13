package com.coffeul.common;

import com.coffeul.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** springdoc이 실제로 배선돼서 OpenAPI 문서 · Swagger UI를 서빙하는지 확인한다. */
class OpenApiIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void menuImageUploadDocumentsMultipartWithoutAuthenticationQuery() throws Exception {
        String body = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode operation = objectMapper.readTree(body).path("paths")
                .path("/api/v1/staff/stores/{storeId}/menu-images").path("post");
        JsonNode content = operation.path("requestBody").path("content");

        assertThat(content.has("multipart/form-data")).isTrue();
        assertThat(content.size()).isEqualTo(1);
        assertThat(content.path("multipart/form-data").path("schema").path("properties")
                .path("file").path("format").asText()).isEqualTo("binary");
        assertThat(operation.path("parameters").size()).isEqualTo(1);
        assertThat(operation.path("parameters").get(0).path("name").asText()).isEqualTo("storeId");
        assertThat(operation.path("parameters").get(0).path("in").asText()).isEqualTo("path");
    }

    @Test
    void OpenAPI_문서에_컨트롤러_경로와_제목이_들어있다() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("Coffeul API"))
                .andExpect(jsonPath("$.paths./api/v1/orders").exists());
    }

    @Test
    void 주문_생성_400_응답_설명에_주문_금액_초과_코드가_들어있다() throws Exception {
        String body = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String description = objectMapper.readTree(body).path("paths").path("/api/v1/orders").path("post")
                .path("responses").path("400").path("description").asText();

        assertThat(description).contains("OD012");
    }

    @Test
    void Swagger_UI가_뜬다() throws Exception {
        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk());
    }
}
