package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.payment.api.StoreSalesReadApi;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StaffSalesPinUnavailableIntegrationTest extends AbstractIntegrationTest {
    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;
    @MockitoSpyBean private StoreSalesReadApi salesReads;

    @Test
    void salesIsUnavailableUntilTheStorePinVerifierIsConnected() throws Exception {
        var fixtures = new TestFixtures(jdbc);
        String unique = UUID.randomUUID().toString();
        long schoolId = fixtures.createSchool("PIN 연동 테스트-" + unique);
        long merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        long storeId = fixtures.createStore(merchantId, schoolId, "PIN 연동 테스트 매장", "OPEN");
        long staffId = fixtures.createStaffAccount(merchantId, "OWNER", "sales-pin-" + unique,
                "test-password", "테스트 사장님", "ACTIVE");
        var owner = new AuthUser(staffId, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, merchantId);
        mvc.perform(get("/api/v1/staff/stores/{storeId}/sales", storeId)
                        .header("Authorization", "Bearer " + tokens.encode(owner, Instant.now()))
                        .header("X-Store-Pin-Proof", "unverified-proof")
                        .param("period", "DAY").param("date", "2026-12-03"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("PIN002"))
                .andExpect(jsonPath("$.data").doesNotExist());
        verify(salesReads, never()).readByApprovalDate(anyLong(), any(), any(), any());
    }
}
