package com.coffeul.menu;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 인기 메뉴: 어제까지 7일(KST)의 결제 완료 주문 건수 상위 3개 중 최소 주문 수를 넘긴 메뉴. 기본 최소 3건. */
class PopularMenuIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private TestFixtures fixtures;
    private long schoolId;
    private long storeId;
    private long memberId;
    private LocalDate today;

    @BeforeEach
    void setUp() {
        fixtures = new TestFixtures(jdbcTemplate);
        String unique = UUID.randomUUID().toString().substring(0, 8);
        schoolId = fixtures.createSchool("테스트대학교-" + unique);
        long merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & 0x7fffffff),
                new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "인기매장", "OPEN");
        memberId = fixtures.createMember(schoolId, "member-" + unique + "@test.ac.kr", "ACTIVE");
        today = LocalDate.now(ZoneId.of("Asia/Seoul"));
    }

    private long menu(String name) {
        return fixtures.createMenuItem(storeId, name, 2000, false);
    }

    private void orders(long menuId, int count, String orderStatus, LocalDate businessDate) {
        for (int i = 0; i < count; i++) {
            long orderId = fixtures.createOrder(memberId, storeId, schoolId, orderStatus);
            fixtures.createOrderLine(orderId, menuId, "메뉴", 2000, 1);
            jdbcTemplate.update("UPDATE `orders` SET `business_date` = ? WHERE `id` = ?", businessDate, orderId);
        }
    }

    private void expectPopular(Long... menuIds) throws Exception {
        List<Integer> expected = List.of(menuIds).stream().map(Long::intValue).toList();
        mockMvc.perform(get("/api/v1/stores/{storeId}/menus", storeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.isPopular == true)].menuId",
                        expected.isEmpty() ? empty() : containsInAnyOrder(expected.toArray())));
    }

    @Test
    void 주문_건수_상위_3개만_인기다() throws Exception {
        long first = menu("1위");
        long second = menu("2위");
        long third = menu("3위");
        long fourth = menu("4위");
        orders(first, 7, "COMPLETED", today.minusDays(1));
        orders(second, 6, "COMPLETED", today.minusDays(2));
        orders(third, 5, "COMPLETED", today.minusDays(3));
        orders(fourth, 4, "COMPLETED", today.minusDays(4));

        expectPopular(first, second, third);
    }

    @Test
    void 상위여도_최소_주문_수를_넘지_못하면_인기가_아니다() throws Exception {
        long enough = menu("4건");
        long boundary = menu("3건");
        orders(enough, 4, "COMPLETED", today.minusDays(1));
        orders(boundary, 3, "COMPLETED", today.minusDays(1));

        expectPopular(enough);
    }

    @Test
    void 어제까지_7일만_센다() throws Exception {
        long inside = menu("7일 전");
        long tooOld = menu("8일 전");
        long todayOnly = menu("오늘");
        orders(inside, 4, "COMPLETED", today.minusDays(7));
        orders(tooOld, 4, "COMPLETED", today.minusDays(8));
        orders(todayOnly, 4, "COMPLETED", today);

        expectPopular(inside);
    }

    @Test
    void 취소_거절_환불_주문은_세지_않는다() throws Exception {
        long canceled = menu("취소");
        long rejected = menu("거절");
        long pending = menu("미결제");
        orders(canceled, 4, "CANCELED", today.minusDays(1));
        orders(rejected, 4, "REJECTED", today.minusDays(1));
        for (int i = 0; i < 4; i++) {
            fixtures.createOrderLine(fixtures.createOrder(memberId, storeId, schoolId, "PENDING_PAYMENT"),
                    pending, "메뉴", 2000, 1);
        }

        expectPopular();
    }

    @Test
    void 한_주문에_같은_메뉴가_여러_줄이어도_한_건이다() throws Exception {
        long menuId = menu("여러줄");
        long orderId = fixtures.createOrder(memberId, storeId, schoolId, "COMPLETED");
        for (int i = 0; i < 5; i++) {
            fixtures.createOrderLine(orderId, menuId, "메뉴", 2000, 3);
        }
        jdbcTemplate.update("UPDATE `orders` SET `business_date` = ? WHERE `id` = ?", today.minusDays(1), orderId);

        expectPopular();
    }

    @Test
    void 숨김_메뉴는_상위_3개_자리를_차지하지_않는다() throws Exception {
        long hidden = menu("숨김");
        long first = menu("1");
        long second = menu("2");
        long third = menu("3");
        orders(hidden, 9, "COMPLETED", today.minusDays(1));
        orders(first, 6, "COMPLETED", today.minusDays(1));
        orders(second, 5, "COMPLETED", today.minusDays(1));
        orders(third, 4, "COMPLETED", today.minusDays(1));
        jdbcTemplate.update("UPDATE `menu_item` SET `status` = 'HIDDEN' WHERE `id` = ?", hidden);

        expectPopular(first, second, third);
    }
}
