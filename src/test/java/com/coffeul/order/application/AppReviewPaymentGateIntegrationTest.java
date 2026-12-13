package com.coffeul.order.application;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.payment.infrastructure.PortOnePaymentClient;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 심사 설정이 꺼진 서버(기본값)는 심사 주문을 차단하고, 일반 매장의 테스트 채널 차단도 유지한다. */
@TestPropertySource(properties = {"coffeul.payment.gateway=portone",
        "coffeul.app-review.portone-channel-key=pinned-review-channel"})
class AppReviewPaymentGateIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;
    @MockitoBean private PortOnePaymentClient portOne;

    private TestFixtures fixtures;
    private long school;

    @BeforeEach
    void prepare() {
        fixtures = new TestFixtures(jdbc);
        school = fixtures.createSchool("심사차단-" + UUID.randomUUID());
    }

    @Test
    void reviewOrderIsBlockedWhileTheServerSettingIsOff() throws Exception {
        long merchant = merchant();
        long store = fixtures.createStore(merchant, school, "Test Cafe", "OPEN");
        jdbc.update("UPDATE store SET app_review = TRUE WHERE id = ?", store);
        jdbc.update("INSERT INTO merchant_pg (merchant_id, pg_provider, secret_ref) VALUES (?, 'APP_REVIEW', 'none')",
                merchant);
        long reviewer = member();
        jdbc.update("UPDATE member SET app_review = TRUE WHERE id = ?", reviewer);

        create(store, menu(store), reviewer).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PY006"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE store_id = ?", Integer.class, store)).isZero();
        verifyNoInteractions(portOne);
    }

    @Test
    void regularStoreStillCannotUseThePinnedTestChannel() throws Exception {
        long merchant = merchant();
        long store = fixtures.createStore(merchant, school, "일반 매장", "OPEN");
        jdbc.update("INSERT INTO merchant_pg (merchant_id, pg_provider, client_key, secret_ref, portone_store_id) "
                + "VALUES (?, 'INICIS_V2', 'pinned-review-channel', 'test-fixture', 'any-store')", merchant);

        create(store, menu(store), member()).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PY006"));
        verifyNoInteractions(portOne);
    }

    private long merchant() {
        return fixtures.createMerchant(String.format("%010d", UUID.randomUUID().hashCode() & 0x7fffffff),
                BigDecimal.ZERO);
    }

    private long member() {
        return fixtures.createMemberWithPassword(school, UUID.randomUUID() + "@test.ac.kr", "gate-fixture-1!", "ACTIVE");
    }

    private long menu(long store) {
        long menu = fixtures.createMenuItem(store, "라떼", 4500, false);
        fixtures.linkMenuItemToCategory(menu, fixtures.createCategory(store, "커피"));
        return menu;
    }

    private ResultActions create(long store, long menu, long member) throws Exception {
        String bearer = "Bearer " + tokens.encode(new AuthUser(member, AuthUser.SubjectType.MEMBER,
                AuthUser.Role.CUSTOMER, school, null), Instant.now());
        return mvc.perform(post("/api/v1/orders").header("Authorization", bearer)
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType("application/json")
                .content(json.writeValueAsString(Map.of("storeId", store, "withdrawalLimitAgreed", true,
                        "items", List.of(Map.of("menuId", menu, "quantity", 1, "optionItemIds", List.of()))))));
    }
}
