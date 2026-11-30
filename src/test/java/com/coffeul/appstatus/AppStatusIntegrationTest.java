package com.coffeul.appstatus;

import com.coffeul.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** B25 — 실제 배선(설정 기본값 · 토큰 없이 호출 · 공통 오류 형식) 확인. 설정 조합은 AppStatusControllerTest가 본다. */
class AppStatusIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void 토큰_없이_부를_수_있고_기본값은_점검_아님이다() throws Exception {
        mockMvc.perform(get("/api/v1/app/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.maintenance.active").value(false))
                .andExpect(jsonPath("$.data.version").doesNotExist())
                .andExpect(jsonPath("$.data.serverTime").exists());
    }

    @Test
    void 앱과_플랫폼을_보내면_버전_정보가_온다() throws Exception {
        mockMvc.perform(get("/api/v1/app/status").param("app", "STAFF").param("platform", "ANDROID")
                        .param("version", "1.0.0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version.updateRequired").value(false));
    }

    @Test
    void 잘못된_값은_400_C001이다() throws Exception {
        mockMvc.perform(get("/api/v1/app/status").param("app", "WEB").param("platform", "ANDROID"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[0].field").value("app"));
    }

    @Test
    void OpenAPI_문서에_경로가_있다() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths./api/v1/app/status").exists());
    }
}
