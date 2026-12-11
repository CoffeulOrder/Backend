package com.coffeul.common;

import com.coffeul.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 관리자 웹(브라우저)이 설정된 출처에서만 API를 부를 수 있다. */
@TestPropertySource(properties = "coffeul.web.admin-allowed-origins=http://localhost:3000, https://admin.example.test")
class AdminWebCorsIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void 허용한_출처의_사전요청은_인증_헤더와_변경_메서드를_허용한다() throws Exception {
        for (String origin : new String[] {"http://localhost:3000", "https://admin.example.test"}) {
            mockMvc.perform(options("/api/v1/staff/stores/1/status")
                            .header("Origin", origin)
                            .header("Access-Control-Request-Method", "PATCH")
                            .header("Access-Control-Request-Headers", "authorization,content-type,idempotency-key"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Access-Control-Allow-Origin", origin))
                    .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        }
    }

    @Test
    void 허용하지_않은_출처는_거절한다() throws Exception {
        mockMvc.perform(options("/api/v1/auth/staff/login")
                        .header("Origin", "https://evil.example.test")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void 인증_실패_응답에도_출처_허용_헤더가_붙어_화면이_오류를_읽을_수_있다() throws Exception {
        mockMvc.perform(get("/api/v1/staff/stores").header("Origin", "http://localhost:3000"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"));
    }
}
