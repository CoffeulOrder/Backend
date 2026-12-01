package com.coffeul.support;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.Clock;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 통합 테스트용 최소 데이터 시딩 헬퍼. 실제 사업자 정보(merchant)는 여전히 가짜 값이며,
 * 프로덕션 시드(menu-seed.sql)와는 별개로 각 테스트가 필요한 것만 최소로 심는다.
 */
public class TestFixtures {

    private static final BCryptPasswordEncoder PASSWORD_ENCODER = new BCryptPasswordEncoder();
    private static final long DEFAULT_REQUEST_TIMEOUT_SECONDS = 180;

    private final JdbcTemplate jdbc;
    private final Clock businessClock;
    private final boolean legacyOrderSchema;
    // uk_orders_pickup_no(store_id, business_date, pickup_no) 충돌 방지 — 테스트마다 새 인스턴스라 1부터 시작해도 안전.
    private final AtomicInteger pickupNoSequence = new AtomicInteger(1);

    public TestFixtures(JdbcTemplate jdbc) {
        this(jdbc, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    public TestFixtures(JdbcTemplate jdbc, Clock businessClock) {
        this(jdbc, businessClock, false);
    }

    public static TestFixtures beforeRequestDeadlineMigration(JdbcTemplate jdbc) {
        return new TestFixtures(jdbc, Clock.system(ZoneId.of("Asia/Seoul")), true);
    }

    private TestFixtures(JdbcTemplate jdbc, Clock businessClock, boolean legacyOrderSchema) {
        this.jdbc = jdbc;
        this.businessClock = businessClock;
        this.legacyOrderSchema = legacyOrderSchema;
    }

    public long createSchool(String name) {
        return insert("INSERT INTO `school` (`name`, `campus`, `status`) VALUES (?, ?, 'ACTIVE')",
                name, "테스트캠퍼스");
    }

    public int countMembersByEmail(String email) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM `member` WHERE `email` = ?",
                Integer.class, email);
        return count == null ? 0 : count;
    }

    public int countTermsAgreements(long memberId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM `terms_agreement` WHERE `member_id` = ?",
                Integer.class, memberId);
        return count == null ? 0 : count;
    }

    /**
     * 인증 토큰이 실제로 소비됐는지 (REQ-EV-005).
     * <p>DATETIME은 시간대가 없어서 드라이버가 Instant로 바로 못 준다. 접속 문자열이 serverTimezone=UTC라
     * 읽어온 값을 UTC로 해석한다 (AbstractIntegrationTest의 컨테이너 설정과 같은 전제).
     */
    public Instant consumedAtOf(String email) {
        Timestamp consumedAt = jdbc.queryForObject(
                "SELECT `consumed_at` FROM `email_verification` WHERE `email` = ? ORDER BY `created_at` DESC LIMIT 1",
                Timestamp.class, email);
        return consumedAt == null ? null : consumedAt.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }

    public long createSchoolEmailDomain(long schoolId, String domain) {
        return insert("INSERT INTO `school_email_domain` (`school_id`, `domain`) VALUES (?, ?)", schoolId, domain);
    }

    public long insertEmailVerification(String email, String purpose, String codeHash,
                                         Instant expiresAt, Instant createdAt) {
        return insert("INSERT INTO `email_verification` (`email`, `purpose`, `code_hash`, `expires_at`, `created_at`) " +
                        "VALUES (?, ?, ?, ?, ?)",
                email, purpose, codeHash, expiresAt, createdAt);
    }

    public int countEmailVerifications(String email) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM `email_verification` WHERE `email` = ?",
                Integer.class, email);
        return count == null ? 0 : count;
    }

    public int attemptCountOf(String email) {
        Integer count = jdbc.queryForObject(
                "SELECT `attempt_count` FROM `email_verification` WHERE `email` = ? ORDER BY `created_at` DESC LIMIT 1",
                Integer.class, email);
        return count == null ? 0 : count;
    }

    public String tokenHashOf(String email) {
        return jdbc.queryForObject(
                "SELECT `token_hash` FROM `email_verification` WHERE `email` = ? ORDER BY `created_at` DESC LIMIT 1",
                String.class, email);
    }

    /** 인증 토큰 만료(30분)를 실제로 기다리지 않고 검증하기 위한 헬퍼. */
    public void expireVerificationToken(String email, Instant tokenExpiresAt) {
        jdbc.update("UPDATE `email_verification` SET `token_expires_at` = ? WHERE `email` = ?",
                tokenExpiresAt, email);
    }

    /** 60초 재발송 제한 · 만료를 테스트에서 실제로 기다리지 않고 검증하기 위한 헬퍼. */
    public void ageEmailVerification(String email, Instant createdAt, Instant expiresAt) {
        jdbc.update("UPDATE `email_verification` SET `created_at` = ?, `expires_at` = ? WHERE `email` = ?",
                createdAt, expiresAt, email);
    }

    public long createMerchant(String businessRegNo, BigDecimal commissionRate) {
        return insert("INSERT INTO `merchant` (`business_name`, `business_reg_no`, `representative_name`, " +
                        "`business_address`, `contact_phone`, `commission_rate`, `status`) " +
                        "VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE')",
                "테스트상호", businessRegNo, "테스트대표", "테스트주소", "010-0000-0000", commissionRate);
    }

    public long createStore(long merchantId, long schoolId, String name, String status) {
        return insert("INSERT INTO `store` (`merchant_id`, `school_id`, `name`, `status`) VALUES (?, ?, ?, ?)",
                merchantId, schoolId, name, status);
    }

    public void setStoreLocationAndNotice(long storeId, String location, String notice) {
        jdbc.update("UPDATE `store` SET `location` = ?, `notice` = ? WHERE `id` = ?", location, notice, storeId);
    }

    public void createBusinessHour(long storeId, int dayOfWeek, LocalTime openTime, LocalTime closeTime, boolean closed) {
        jdbc.update("INSERT INTO `store_business_hour` (`store_id`, `day_of_week`, `open_time`, `close_time`, `is_closed`) " +
                        "VALUES (?, ?, ?, ?, ?)",
                storeId, dayOfWeek, openTime, closeTime, closed);
    }

    public long createMember(long schoolId, String email, String status) {
        return insert("INSERT INTO `member` (`school_id`, `email`, `password_hash`, `name`, `status`) " +
                        "VALUES (?, ?, ?, ?, ?)",
                schoolId, email, "{bcrypt}테스트해시", "테스트회원", status);
    }

    public long createMemberWithPassword(long schoolId, String email, String rawPassword, String status) {
        return insert("INSERT INTO `member` (`school_id`, `email`, `password_hash`, `name`, `status`, `student_verified_at`) " +
                        "VALUES (?, ?, ?, ?, ?, ?)",
                schoolId, email, PASSWORD_ENCODER.encode(rawPassword), "테스트회원", status, businessClock.instant());
    }

    public long createStaffAccount(Long merchantId, String role, String loginId, String rawPassword,
                                    String name, String status) {
        return insert("INSERT INTO `staff_account` (`merchant_id`, `role`, `login_id`, `password_hash`, " +
                        "`name`, `status`) VALUES (?, ?, ?, ?, ?, ?)",
                merchantId, role, loginId, PASSWORD_ENCODER.encode(rawPassword), name, status);
    }

    public void createStaffStore(long staffAccountId, long storeId) {
        jdbc.update("INSERT INTO `staff_store` (`staff_account_id`, `store_id`) VALUES (?, ?)",
                staffAccountId, storeId);
    }

    public int countRefreshTokensBySubject(String subjectType, long subjectId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM `refresh_token` WHERE `subject_type` = ? AND `subject_id` = ?",
                Integer.class, subjectType, subjectId);
        return count == null ? 0 : count;
    }

    public int countActiveRefreshTokensBySubject(String subjectType, long subjectId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM `refresh_token` WHERE `subject_type` = ? AND `subject_id` = ? AND `revoked_at` IS NULL",
                Integer.class, subjectType, subjectId);
        return count == null ? 0 : count;
    }

    /** 재사용 감지의 30초 유예 창을 테스트에서 실제로 기다리지 않고 검증하기 위한 헬퍼. */
    public void ageRefreshTokenRevocation(String tokenHash, Instant revokedAt) {
        jdbc.update("UPDATE `refresh_token` SET `revoked_at` = ? WHERE `token_hash` = ?", revokedAt, tokenHash);
    }

    public long createCategory(long storeId, String name) {
        return insert("INSERT INTO `category` (`store_id`, `name`) VALUES (?, ?)", storeId, name);
    }

    public long createMenuItem(long storeId, String name, int basePrice, boolean soldOut) {
        return insert("INSERT INTO `menu_item` (`store_id`, `name`, `base_price`, `is_sold_out`) VALUES (?, ?, ?, ?)",
                storeId, name, basePrice, soldOut);
    }

    public void linkMenuItemToCategory(long menuItemId, long categoryId) {
        jdbc.update("INSERT INTO `menu_item_category` (`menu_item_id`, `category_id`) VALUES (?, ?)",
                menuItemId, categoryId);
    }

    public long createOptionGroup(long menuItemId, String name, String optionType,
                                   boolean required, int minSelect, int maxSelect) {
        return insert("INSERT INTO `option_group` (`menu_item_id`, `name`, `option_type`, `is_required`, " +
                        "`min_select`, `max_select`) VALUES (?, ?, ?, ?, ?, ?)",
                menuItemId, name, optionType, required, minSelect, maxSelect);
    }

    public long createOptionItem(long optionGroupId, String name, int priceDelta, boolean isDefault) {
        return insert("INSERT INTO `option_item` (`option_group_id`, `name`, `price_delta`, `is_default`) " +
                        "VALUES (?, ?, ?, ?)",
                optionGroupId, name, priceDelta, isDefault);
    }

    /** SM-7 탈퇴가 푸시 토큰을 비활성으로 바꾸는지 보려고 심는 행. */
    public long createDeviceToken(String ownerType, long ownerId) {
        return insert(
                "INSERT INTO `device_token` (`owner_type`, `owner_id`, `app_type`, `expo_push_token`, "
                        + "`platform`, `is_active`, `last_registered_at`) VALUES (?, ?, ?, ?, ?, TRUE, ?)",
                ownerType, ownerId, "CUSTOMER",
                "ExponentPushToken[" + UUID.randomUUID() + "]", "IOS", Instant.now());
    }

    public int countActiveDeviceTokens(String ownerType, long ownerId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM `device_token` WHERE `owner_type` = ? AND `owner_id` = ? AND `is_active` = TRUE",
                Integer.class, ownerType, ownerId);
        return count == null ? 0 : count;
    }

    public int countOrdersByMember(long memberId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM `orders` WHERE `member_id` = ?", Integer.class, memberId);
        return count == null ? 0 : count;
    }

    /**
     * 상태 전이(MS-22~26)를 거치지 않고 임의 상태의 주문 행을 직접 심는다. ck_orders_placed는
     * PENDING_PAYMENT·EXPIRED가 아니면 placed_at·business_date·pickup_no를 요구하고,
     * ck_orders_reject_reason은 REJECTED에 reject_reason_code를 요구해서 상태별로 채워 넣는다.
     */
    public long createOrder(long memberId, long storeId, long schoolId, String status) {
        boolean placed = !"PENDING_PAYMENT".equals(status) && !"EXPIRED".equals(status);
        String rejectReasonCode = "REJECTED".equals(status) ? "OTHER" : null;
        Instant now = businessClock.instant();

        boolean snapshot = !legacyOrderSchema && "REQUESTED".equals(status);
        String deadlineColumn = snapshot ? ", `request_deadline_at`" : "";
        String deadlineParameter = snapshot ? ", ?" : "";
        var values = new ArrayList<Object>(Arrays.asList(
                "CF-TEST-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                memberId, storeId, schoolId, status,
                placed ? LocalDate.ofInstant(now, businessClock.getZone()) : null,
                placed ? pickupNoSequence.getAndIncrement() : null,
                4000, 0, 4000,
                rejectReasonCode,
                now, new BigDecimal("0.0300"),
                UUID.randomUUID().toString(), "0".repeat(64), now.plusSeconds(1200),
                placed ? now : null));
        if (snapshot) {
            values.add(now.plusSeconds(DEFAULT_REQUEST_TIMEOUT_SECONDS));
        }
        return insert(
                "INSERT INTO `orders` (`order_code`, `member_id`, `store_id`, `school_id`, `status`, " +
                        "`business_date`, `pickup_no`, `subtotal_amount`, `discount_amount`, `total_amount`, " +
                        "`reject_reason_code`, `withdrawal_limit_agreed_at`, `commission_rate_snapshot`, " +
                        "`idempotency_key`, `request_hash`, `expires_at`, `placed_at`" + deadlineColumn + ") " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?" + deadlineParameter + ")",
                values.toArray());
    }

    /** 결제 대기 만료 작업(OrderExpiryJob)을 실제로 1분씩 기다리지 않고 검증하기 위한 헬퍼. */
    public void ageOrderExpiresAt(long orderId, Instant expiresAt) {
        jdbc.update("UPDATE `orders` SET `expires_at` = ? WHERE `id` = ?", expiresAt, orderId);
    }

    /**
     * MS-16(주문 생성) API로 실제 order_line · order_line_option까지 만든 주문을, 상태 전이(MS-22~26)
     * 없이 원하는 상태로 바로 승격시킨다. createOrder와 같은 규칙(ck_orders_placed · ck_orders_reject_reason)을 따른다.
     */
    public void promoteOrderStatus(long orderId, String status) {
        boolean placed = !"PENDING_PAYMENT".equals(status) && !"EXPIRED".equals(status);
        String rejectReasonCode = "REJECTED".equals(status) ? "OTHER" : null;
        Instant now = businessClock.instant();
        Instant requestDeadline = "REQUESTED".equals(status) ? now.plusSeconds(DEFAULT_REQUEST_TIMEOUT_SECONDS) : null;
        jdbc.update("UPDATE `orders` SET `status` = ?, `business_date` = ?, `pickup_no` = ?, `placed_at` = ?, " +
                        "`reject_reason_code` = ?, `request_deadline_at` = ? WHERE `id` = ?",
                status, placed ? LocalDate.ofInstant(now, businessClock.getZone()) : null, placed ? pickupNoSequence.getAndIncrement() : null,
                placed ? now : null, rejectReasonCode, requestDeadline, orderId);
    }

    /**
     * 주문 항목(order_line)을 직접 넣는다. 조회 API(MS-17 · MS-18) 테스트가 주문 생성 API(MS-16)에 기대지 않게 하려는 것이다 —
     * MS-16은 인증 방식이 바뀔 예정이라 거기에 묶이면 무관한 테스트가 같이 깨진다.
     */
    public long createOrderLine(long orderId, long menuItemId, String menuName, int unitPrice, int quantity) {
        return insert(
                "INSERT INTO `order_line` (`order_id`, `menu_item_id`, `menu_name_snapshot`, `base_price_snapshot`, " +
                        "`unit_price`, `quantity`, `line_amount`) VALUES (?, ?, ?, ?, ?, ?, ?)",
                orderId, menuItemId, menuName, unitPrice, unitPrice, quantity, unitPrice * quantity);
    }

    public long createOrderLineOption(long orderLineId, long optionItemId, String groupName, String itemName) {
        return insert(
                "INSERT INTO `order_line_option` (`order_line_id`, `option_item_id`, `option_group_name_snapshot`, " +
                        "`option_item_name_snapshot`, `price_delta_snapshot`) VALUES (?, ?, ?, ?, 0)",
                orderLineId, optionItemId, groupName, itemName);
    }

    /** 목록 정렬(created_at)과 대기 순서(placed_at)를 테스트에서 명시적으로 잡는다. */
    public void setOrderTimes(long orderId, Instant createdAt, Instant placedAt) {
        Instant requestDeadline = placedAt == null ? null : placedAt.plusSeconds(DEFAULT_REQUEST_TIMEOUT_SECONDS);
        jdbc.update("UPDATE `orders` SET `created_at` = ?, `placed_at` = ?, `request_deadline_at` = "
                        + "CASE WHEN `status` = 'REQUESTED' OR `request_deadline_at` IS NOT NULL THEN ? ELSE NULL END WHERE `id` = ?",
                createdAt, placedAt, requestDeadline, orderId);
    }

    /** 취소 · 거절 시각처럼 MS-19 · MS-23이 채울 값을 조회 테스트에서 미리 넣는다. column은 아래 둘만 허용한다. */
    public void setOrderEventTime(long orderId, String column, Instant at) {
        if (!"canceled_at".equals(column) && !"rejected_at".equals(column)) {
            throw new IllegalArgumentException("허용하지 않는 컬럼: " + column);
        }
        jdbc.update("UPDATE `orders` SET `" + column + "` = ? WHERE `id` = ?", at, orderId);
    }

    private long insert(String sql, Object... args) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            return ps;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }
}
