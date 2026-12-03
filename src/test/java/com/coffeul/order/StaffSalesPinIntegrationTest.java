package com.coffeul.order;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.payment.api.StoreSalesReadApi;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StaffSalesPinIntegrationTest extends AbstractIntegrationTest {
    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final String PIN = "/api/v1/staff/stores/{storeId}/pin";
    private static final String SALES = "/api/v1/staff/stores/{storeId}/sales";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private ObjectMapper json;
    @MockitoSpyBean private StoreSalesReadApi salesReads;

    private long storeId;
    private String owner;
    private String staff;
    private LocalDate date;

    @BeforeEach
    void setUp() throws Exception {
        var fixtures = new TestFixtures(jdbc);
        String unique = UUID.randomUUID().toString();
        long schoolId = fixtures.createSchool("PIN 연동 테스트-" + unique);
        long merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "PIN 연동 테스트 매장", "OPEN");
        long ownerId = fixtures.createStaffAccount(merchantId, "OWNER", "sales-owner-" + unique,
                "test-password", "테스트 사장님", "ACTIVE");
        long staffId = fixtures.createStaffAccount(merchantId, "STAFF", "sales-staff-" + unique,
                "test-password", "테스트 직원", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        owner = bearer(ownerId, AuthUser.Role.OWNER, merchantId);
        staff = bearer(staffId, AuthUser.Role.STAFF, merchantId);
        date = LocalDate.now(KST);
        setPin("4321");
    }

    @Test
    void assignedStaffCanReadSalesWithIssuedSalesProof() throws Exception {
        readSales(issueProof("SALES"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.days[0].date").value(date.toString()))
                .andExpect(jsonPath("$.data.totals.netAmount").value(0));

        verify(salesReads).readByApprovalDate(storeId, date, date.plusDays(1), KST);
    }

    @Test
    void rejectsMissingOrInvalidProofBeforeReadingSales() throws Exception {
        assertProofRejected(readSales(null));
        assertProofRejected(readSales("unverified-proof"));
        verify(salesReads, never()).readByApprovalDate(anyLong(), any(), any(), any());
    }

    @Test
    void rejectsMenuWriteProofBeforeReadingSales() throws Exception {
        assertProofRejected(readSales(issueProof("MENU_WRITE")));
        verify(salesReads, never()).readByApprovalDate(anyLong(), any(), any(), any());
    }

    @Test
    void rejectsOldSalesProofAfterOwnerResetsPin() throws Exception {
        String oldProof = issueProof("SALES");
        setPin("9876");

        assertProofRejected(readSales(oldProof));
        verify(salesReads, never()).readByApprovalDate(anyLong(), any(), any(), any());
    }

    private void assertProofRejected(ResultActions result) throws Exception {
        result.andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PIN001"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    private ResultActions readSales(String proof) throws Exception {
        var request = get(SALES, storeId)
                .header("Authorization", staff)
                .param("period", "DAY")
                .param("date", date.toString());
        if (proof != null) {
            request.header("X-Store-Pin-Proof", proof);
        }
        return mvc.perform(request);
    }

    private void setPin(String pin) throws Exception {
        mvc.perform(put(PIN, storeId).header("Authorization", owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("pin", pin))))
                .andExpect(status().isOk());
    }

    private String issueProof(String scope) throws Exception {
        String response = mvc.perform(post(PIN + "/proofs", storeId).header("Authorization", staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("pin", "4321", "scope", scope))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response).path("data").path("proof").asText();
    }

    private String bearer(long accountId, AuthUser.Role role, long merchantId) {
        var user = new AuthUser(accountId, AuthUser.SubjectType.STAFF, role, null, merchantId);
        return "Bearer " + tokens.encode(user, Instant.now());
    }
}
