package com.coffeul.file;

import com.coffeul.AbstractIntegrationTest;
import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.infrastructure.JwtAccessTokenService;
import com.coffeul.file.api.MenuImageKeys;
import com.coffeul.file.application.TestImages;
import com.coffeul.support.TestFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** B22 메뉴 사진 업로드 엔드투엔드 — 실제 권한 판정(staff_store)과 로컬 저장소까지. */
class MenuImageUploadIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JwtAccessTokenService jwtAccessTokenService;
    @Value("${coffeul.file.local-dir}")
    private String localDir;

    private long schoolId;
    private long merchantId;
    private long storeId;
    private long otherStoreId;
    private String staffAuth;
    private String ownerAuth;
    private String otherMerchantOwnerAuth;
    private String customerAuth;

    @BeforeEach
    void setUp() {
        TestFixtures fixtures = new TestFixtures(jdbcTemplate);
        String unique = UUID.randomUUID().toString().substring(0, 8);
        schoolId = fixtures.createSchool("사진테스트대-" + unique);
        merchantId = fixtures.createMerchant(String.format("%010d", unique.hashCode() & 0x7fffffff), new BigDecimal("0.0300"));
        storeId = fixtures.createStore(merchantId, schoolId, "사진매장", "OPEN");
        otherStoreId = fixtures.createStore(merchantId, schoolId, "배정안된매장", "OPEN");

        long staffId = fixtures.createStaffAccount(merchantId, "STAFF", "img-staff-" + unique, "pw1234!!", "직원", "ACTIVE");
        fixtures.createStaffStore(staffId, storeId);
        staffAuth = authFor(new AuthUser(staffId, AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, merchantId));

        long ownerId = fixtures.createStaffAccount(merchantId, "OWNER", "img-owner-" + unique, "pw1234!!", "사장", "ACTIVE");
        ownerAuth = authFor(new AuthUser(ownerId, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, merchantId));

        long otherMerchantId = fixtures.createMerchant(String.format("%010d", (unique + "x").hashCode() & 0x7fffffff), new BigDecimal("0.0300"));
        long otherOwnerId = fixtures.createStaffAccount(otherMerchantId, "OWNER", "img-other-" + unique, "pw1234!!", "남의사장", "ACTIVE");
        otherMerchantOwnerAuth = authFor(new AuthUser(otherOwnerId, AuthUser.SubjectType.STAFF, AuthUser.Role.OWNER, null, otherMerchantId));

        long memberId = fixtures.createMember(schoolId, "img-" + unique + "@test.ac.kr", "ACTIVE");
        customerAuth = authFor(new AuthUser(memberId, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, schoolId, null));
    }

    private String authFor(AuthUser user) {
        return "Bearer " + jwtAccessTokenService.encode(user, Instant.now());
    }

    private static MockMultipartFile file(String name, String contentType, byte[] content) {
        return new MockMultipartFile("file", name, contentType, content);
    }

    private String url(long store) {
        return "/api/v1/staff/stores/" + store + "/menu-images";
    }

    @Test
    void 배정된_직원이_올리면_키와_주소를_받고_파일이_저장된다() throws Exception {
        byte[] image = TestImages.jpeg();

        String body = mockMvc.perform(multipart(url(storeId)).file(file("라떼.jpg", "image/jpeg", image))
                        .header("Authorization", staffAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.imageUrl").exists())
                .andReturn().getResponse().getContentAsString();

        JsonNode data = objectMapper.readTree(body).path("data");
        String key = data.path("imageKey").asText();
        assertThat(MenuImageKeys.belongsToStore(key, storeId)).isTrue();
        assertThat(key).endsWith(".jpg");
        assertThat(data.path("imageUrl").asText()).endsWith("/" + key);
        assertThat(Files.readAllBytes(Path.of(localDir).resolve(key))).isEqualTo(image);
    }

    @Test
    void 사장은_자기_매장_어디에나_올릴_수_있다() throws Exception {
        mockMvc.perform(multipart(url(otherStoreId)).file(file("a.png", "image/png", TestImages.png()))
                        .header("Authorization", ownerAuth))
                .andExpect(status().isOk());
    }

    @ParameterizedTest
    @CsvSource({
            "OWNER,INACTIVE", "OWNER,DELETED", "OWNER,ROLE_CHANGED", "OWNER,MERCHANT_CHANGED",
            "STAFF,INACTIVE", "STAFF,DELETED", "STAFF,ROLE_CHANGED", "STAFF,MERCHANT_CHANGED",
            "ADMIN,INACTIVE", "ADMIN,DELETED", "ADMIN,ROLE_CHANGED"
    })
    void changedAccountCannotUploadWithPreviouslyIssuedToken(String role, String change) throws Exception {
        TestFixtures fixtures = new TestFixtures(jdbcTemplate);
        Long accountMerchantId = role.equals("ADMIN") ? null : merchantId;
        long accountId = fixtures.createStaffAccount(accountMerchantId, role,
                "img-revoked-" + UUID.randomUUID(), "pw1234!!", "검증계정", "ACTIVE");
        if (role.equals("STAFF")) {
            fixtures.createStaffStore(accountId, storeId);
        }
        String previousAuth = authFor(new AuthUser(accountId, AuthUser.SubjectType.STAFF,
                AuthUser.Role.valueOf(role), null, accountMerchantId));
        switch (change) {
            case "INACTIVE" -> jdbcTemplate.update("UPDATE staff_account SET status='INACTIVE' WHERE id=?", accountId);
            case "DELETED" -> {
                jdbcTemplate.update("DELETE FROM staff_store WHERE staff_account_id=?", accountId);
                jdbcTemplate.update("DELETE FROM staff_account WHERE id=?", accountId);
            }
            case "ROLE_CHANGED" -> jdbcTemplate.update("UPDATE staff_account SET role=?, merchant_id=? WHERE id=?",
                    role.equals("OWNER") ? "STAFF" : "OWNER", merchantId, accountId);
            case "MERCHANT_CHANGED" -> {
                long newMerchantId = fixtures.createMerchant(
                        String.format("%010d", UUID.randomUUID().hashCode() & 0x7fffffff), new BigDecimal("0.0300"));
                jdbcTemplate.update("UPDATE staff_account SET merchant_id=? WHERE id=?", newMerchantId, accountId);
            }
            default -> throw new IllegalArgumentException("Unknown account change: " + change);
        }
        long before = storedImageCount();

        mockMvc.perform(multipart(url(storeId)).file(file("a.jpg", "image/jpeg", TestImages.jpeg()))
                        .header("Authorization", previousAuth))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_004"));

        assertThat(storedImageCount()).isEqualTo(before);
    }

    @Test
    void activeAdminWithoutMerchantCanUpload() throws Exception {
        long adminId = new TestFixtures(jdbcTemplate).createStaffAccount(null, "ADMIN",
                "img-admin-" + UUID.randomUUID(), "pw1234!!", "운영자", "ACTIVE");
        String adminAuth = authFor(new AuthUser(adminId, AuthUser.SubjectType.STAFF, AuthUser.Role.ADMIN, null, null));

        mockMvc.perform(multipart(url(storeId)).file(file("a.jpg", "image/jpeg", TestImages.jpeg()))
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk());
    }

    private long storedImageCount() throws Exception {
        Path storeDirectory = Path.of(localDir).resolve("menus").resolve(Long.toString(storeId));
        if (!Files.exists(storeDirectory)) {
            return 0;
        }
        try (Stream<Path> files = Files.walk(storeDirectory)) {
            return files.filter(Files::isRegularFile).count();
        }
    }

    @Test
    void 확장자와_ContentType을_속여도_실제_내용으로_판별한다() throws Exception {
        // 이름은 jpg인데 내용은 PNG → png로 저장한다.
        String body = mockMvc.perform(multipart(url(storeId)).file(file("fake.jpg", "image/jpeg", TestImages.png()))
                        .header("Authorization", staffAuth))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(objectMapper.readTree(body).path("data").path("imageKey").asText()).endsWith(".png");

        // 이름은 jpg인데 내용은 HTML → 거절한다.
        mockMvc.perform(multipart(url(storeId)).file(file("x.jpg", "image/jpeg", "<html>".getBytes()))
                        .header("Authorization", staffAuth))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FL001"));
    }

    @Test
    void 배정되지_않은_매장에는_못_올린다() throws Exception {
        mockMvc.perform(multipart(url(otherStoreId)).file(file("a.jpg", "image/jpeg", TestImages.jpeg()))
                        .header("Authorization", staffAuth))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_004"));
    }

    @Test
    void 다른_사업자의_사장은_못_올린다() throws Exception {
        mockMvc.perform(multipart(url(storeId)).file(file("a.jpg", "image/jpeg", TestImages.jpeg()))
                        .header("Authorization", otherMerchantOwnerAuth))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_004"));
    }

    @Test
    void 고객_토큰은_403_C003이다() throws Exception {
        mockMvc.perform(multipart(url(storeId)).file(file("a.jpg", "image/jpeg", TestImages.jpeg()))
                        .header("Authorization", customerAuth))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("C003"));
    }

    @Test
    void 토큰이_없으면_401이다() throws Exception {
        mockMvc.perform(multipart(url(storeId)).file(file("a.jpg", "image/jpeg", TestImages.jpeg())))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("C002"));
    }

    @Test
    void 없는_매장은_404_ST001이다() throws Exception {
        mockMvc.perform(multipart(url(999_999_999L)).file(file("a.jpg", "image/jpeg", TestImages.jpeg()))
                        .header("Authorization", ownerAuth))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ST001"));
    }

    @Test
    void 받지_않는_형식은_400_FL001이다() throws Exception {
        mockMvc.perform(multipart(url(storeId)).file(file("a.gif", "image/gif", TestImages.gif()))
                        .header("Authorization", staffAuth))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FL001"));
    }

    @Test
    void 한도를_넘으면_413_FL002다() throws Exception {
        mockMvc.perform(multipart(url(storeId)).file(file("big.jpg", "image/jpeg", TestImages.jpegOfSize(5 * 1024 * 1024 + 1)))
                        .header("Authorization", staffAuth))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("FL002"));
    }

    @Test
    void file_파트가_없으면_400_C001이다() throws Exception {
        mockMvc.perform(multipart(url(storeId)).file(new MockMultipartFile("photo", "a.jpg", "image/jpeg", TestImages.jpeg()))
                        .header("Authorization", staffAuth))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"))
                .andExpect(jsonPath("$.errors[0].field").value("file"));
    }

    @Test
    void multipart가_아니면_400_C001이다() throws Exception {
        mockMvc.perform(post(url(storeId)).contentType("application/json").content("{}")
                        .header("Authorization", staffAuth))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("C001"));
    }
}
