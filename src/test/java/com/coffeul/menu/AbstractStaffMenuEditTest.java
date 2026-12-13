package com.coffeul.menu;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.file.api.MenuImageKeys;
import com.coffeul.store.application.StorePinService;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 점주(매장) 앱 메뉴 편집 API(B-2) 통합 테스트의 공통 준비물.
 * 매장 PIN 증명은 {@link StorePinService}를 목으로 바꿔 증명 검증 결과(통과 · 만료)를 직접 정한다 —
 * 증명 발급 · 서명 자체는 store 모듈의 테스트가 이미 다룬다.
 */
@ActiveProfiles("dev")
@TestPropertySource(properties = {"coffeul.payment.gateway=fake", "coffeul.dev.payment-flow-enabled=true",
        "coffeul.cdn.base-url=https://cdn.test"})
abstract class AbstractStaffMenuEditTest extends AbstractIntegrationTest {

    protected static final String PROOF = "synthetic-menu-proof";
    protected static final String MENUS = "/api/v1/staff/stores/{storeId}/menus";
    protected static final String OPTION_GROUPS = "/api/v1/staff/stores/{storeId}/option-groups";

    @MockitoBean protected StorePinService pin;

    @Autowired protected MockMvc mvc;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected ObjectMapper mapper;
    @Autowired protected JwtAccessTokenService tokens;

    protected TestFixtures fixtures;
    protected long schoolId;
    protected long merchantId;
    /** 편집 테스트의 기본 매장. 마감(CLOSED) 상태다. */
    protected long storeId;
    protected long otherStoreId;
    protected long ownerId;
    protected long staffId;
    protected long categoryId;
    protected long secondCategoryId;
    protected long otherStoreCategoryId;
    protected String owner;
    protected String staff;
    protected String customer;
    protected String unique;

    @BeforeEach
    void setUpStaffMenuEdit() {
        fixtures = new TestFixtures(jdbc);
        unique = UUID.randomUUID().toString();
        schoolId = fixtures.createSchool("메뉴 편집-" + unique);
        merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & Integer.MAX_VALUE),
                new BigDecimal("0.0300"));
        jdbc.update("INSERT INTO merchant_pg (merchant_id,pg_provider,client_key,secret_ref) "
                + "VALUES (?,'FAKE','synthetic-test-client','fake://synthetic-test')", merchantId);
        storeId = fixtures.createStore(merchantId, schoolId, "편집 매장", "CLOSED");
        otherStoreId = fixtures.createStore(merchantId, schoolId, "다른 매장", "CLOSED");
        categoryId = fixtures.createCategory(storeId, "COFFEE");
        secondCategoryId = fixtures.createCategory(storeId, "DESSERT");
        otherStoreCategoryId = fixtures.createCategory(otherStoreId, "COFFEE");
        ownerId = fixtures.createStaffAccount(merchantId, "OWNER", "owner-" + unique, "test-password", "사장님", "ACTIVE");
        staffId = fixtures.createStaffAccount(merchantId, "STAFF", "staff-" + unique, "test-password", "직원", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        owner = authorization(new AuthUser(ownerId, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, merchantId));
        staff = authorization(new AuthUser(staffId, AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, merchantId));
        long memberId = fixtures.createMember(schoolId, unique + "@test.ac.kr", "ACTIVE");
        customer = authorization(new AuthUser(memberId, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null));
    }

    protected String authorization(AuthUser user) {
        return "Bearer " + tokens.encode(user, Instant.now());
    }

    /** 이 매장에서 올린 것으로 인정되는 사진 키. */
    protected String imageKey(long forStore) {
        return MenuImageKeys.of(forStore, UUID.randomUUID().toString(), "jpg");
    }

    /** 키 순서를 지키는 JSON 객체. 값이 null인 항목은 넣지 않는다(앱의 Gson이 null을 보내지 않는 것과 같다). */
    protected static Map<String, Object> obj(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                map.put((String) keyValues[i], keyValues[i + 1]);
            }
        }
        return map;
    }

    protected static Map<String, Object> option(String name, int priceDelta) {
        return obj("name", name, "priceDelta", priceDelta);
    }

    protected static Map<String, Object> group(String name, boolean required, Map<String, Object>... options) {
        return obj("name", name, "required", required, "options", List.of(options));
    }

    /** 메뉴 쓰기 요청의 기본 본문. */
    protected Map<String, Object> menuBody(String name, int price) {
        return obj("name", name, "price", price, "description", "설명", "categoryId", categoryId, "visible", true);
    }

    protected ResultActions send(HttpMethod method, String path, String auth, String proof, Object body, Object... vars)
            throws Exception {
        MockHttpServletRequestBuilder builder = request(method, path, vars);
        if (auth != null) {
            builder.header("Authorization", auth);
        }
        if (proof != null) {
            builder.header("X-Store-Pin-Proof", proof);
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON)
                    .content(body instanceof String text ? text : mapper.writeValueAsString(body));
        }
        return mvc.perform(builder);
    }

    /** 사장님 계정 + 유효한 증명으로 보낸다. */
    protected ResultActions ownerSend(HttpMethod method, String path, Object body, Object... vars) throws Exception {
        return send(method, path, owner, PROOF, body, vars);
    }

    protected JsonNode data(ResultActions result) throws Exception {
        return mapper.readTree(result.andReturn().getResponse().getContentAsString()).path("data");
    }

    protected long createMenu(String name, int price) throws Exception {
        return data(ownerSend(HttpMethod.POST, MENUS, menuBody(name, price), storeId)).path("menuId").asLong();
    }

    protected List<Long> longs(JsonNode array) {
        List<Long> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asLong()));
        return values;
    }
}
