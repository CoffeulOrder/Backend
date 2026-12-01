package com.coffeul.store;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import(PickupHoldSettingsIntegrationTest.BusinessClock.class)
@TestPropertySource(properties = "coffeul.order.request-timeout.enabled=false")
class PickupHoldSettingsIntegrationTest extends AbstractIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-01T08:57:00Z");
    private static final String SETTINGS = "/api/v1/staff/stores/{storeId}/pickup-hold-settings";
    private static final String BOARD = "/api/v1/staff/stores/{storeId}/orders/active";

    @TestConfiguration(proxyBeanMethods = false)
    static class BusinessClock {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneId.of("Asia/Seoul"));
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtAccessTokenService tokens;
    @Autowired private Clock clock;

    private TestFixtures fixtures;
    private long storeId;
    private long schoolId;
    private long memberId;
    private String owner;
    private String staff;
    private String otherOwner;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbc, clock);
        String key = UUID.randomUUID().toString();
        schoolId = fixtures.createSchool("픽업시간-" + key);
        int businessNumber = key.hashCode() & 0x0fffffff;
        long merchantId = fixtures.createMerchant(String.format("%09d1", businessNumber), new BigDecimal("0.0300"));
        long otherMerchantId = fixtures.createMerchant(String.format("%09d2", businessNumber), new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "픽업시간 매장", "OPEN");
        memberId = fixtures.createMember(schoolId, key + "@test.ac.kr", "ACTIVE");
        long ownerId = fixtures.createStaffAccount(merchantId, "OWNER", "owner-" + key, "StrongTest123!", "테스트", "ACTIVE");
        long staffId = fixtures.createStaffAccount(merchantId, "STAFF", "staff-" + key, "StrongTest123!", "테스트", "ACTIVE");
        long otherId = fixtures.createStaffAccount(otherMerchantId, "OWNER", "other-" + key, "StrongTest123!", "테스트", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        owner = auth(ownerId, merchantId, AuthUser.Role.OWNER);
        staff = auth(staffId, merchantId, AuthUser.Role.STAFF);
        otherOwner = auth(otherId, otherMerchantId, AuthUser.Role.OWNER);
    }

    @Test
    void 기본값과_가장_짧은_라스트오더_간격을_반환한다() throws Exception {
        mvc.perform(get(SETTINGS, storeId).header("Authorization", staff))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.holdMinutes").value(20));
        update(owner, 4, "18:00").andExpect(status().isBadRequest());
        update(owner, 16, "18:00").andExpect(status().isBadRequest());
        update(owner, 15, "18:00").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.minHoldMinutes").value(5))
                .andExpect(jsonPath("$.data.maxHoldMinutes").value(15));
        mvc.perform(get(SETTINGS, storeId).header("Authorization", owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.holdMinutes").value(15));
    }

    @Test
    void 다른_사업자와_직원은_설정을_저장할_수_없다() throws Exception {
        update(staff, 10, "18:00").andExpect(status().isForbidden());
        update(otherOwner, 10, "18:00").andExpect(status().isForbidden());
        mvc.perform(get(SETTINGS, storeId).header("Authorization", otherOwner)).andExpect(status().isForbidden());
    }

    @Test
    void 마감으로_제한한_기한을_저장하고_설정_변경과_보드_재조회에도_유지한다() throws Exception {
        update(owner, 15, "18:00").andExpect(status().isOk());
        long id = fixtures.createOrder(memberId, storeId, schoolId, "MAKING");
        mvc.perform(post("/api/v1/staff/orders/{id}/ready", id).header("Authorization", staff))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.cleanupAvailableAt").value("2026-12-01T18:00:00+09:00"));
        update(owner, 15, "18:30").andExpect(status().isOk());
        mvc.perform(get(BOARD, storeId).header("Authorization", staff)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders[0].cleanupAvailableAt").value("2026-12-01T18:00:00+09:00"));
        String customer = "Bearer " + tokens.encode(new AuthUser(memberId, AuthUser.SubjectType.MEMBER,
                AuthUser.Role.CUSTOMER, schoolId, null), Instant.now());
        mvc.perform(get("/api/v1/orders/{id}", id).header("Authorization", customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pickupDeadline").value("2026-12-01T18:00:00+09:00"));
        mvc.perform(post("/api/v1/staff/orders/{id}/cleanup", id).header("Authorization", staff))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.data.cleanupAvailableAt").value("2026-12-01T18:00:00+09:00"));
    }

    @Test
    void 주문_보드는_회원의_실명보다_닉네임을_표시한다() throws Exception {
        jdbc.update("UPDATE member SET name=?, nickname=? WHERE id=?", "테스트실명", "픽업별명", memberId);
        fixtures.createOrder(memberId, storeId, schoolId, "REQUESTED");
        mvc.perform(get(BOARD, storeId).header("Authorization", staff)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders[0].customerName").value("픽업별명"));
    }

    private String auth(long id, long merchantId, AuthUser.Role role) {
        return "Bearer " + tokens.encode(new AuthUser(id, AuthUser.SubjectType.STAFF, role, null, merchantId), Instant.now());
    }

    private ResultActions update(String auth, int hold, String closeTime) throws Exception {
        String days = IntStream.rangeClosed(1, 7).mapToObj(day -> switch (day) {
            case 2 -> "{\"dayOfWeek\":2,\"closed\":false,\"openTime\":\"09:00\",\"lastOrderTime\":\"17:35\",\"closeTime\":\"" + closeTime + "\"}";
            case 3 -> "{\"dayOfWeek\":3,\"closed\":false,\"openTime\":\"09:00\",\"lastOrderTime\":\"17:45\",\"closeTime\":\"18:00\"}";
            default -> "{\"dayOfWeek\":" + day + ",\"closed\":true}";
        }).collect(Collectors.joining(","));
        return mvc.perform(patch(SETTINGS, storeId).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"holdMinutes\":" + hold + ",\"days\":[" + days + "]}"));
    }
}
