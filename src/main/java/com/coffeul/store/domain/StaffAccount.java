package com.coffeul.store.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** schema.sql `staff_account` 테이블 매핑. OWNER=사장님, STAFF=직원(태블릿), ADMIN=운영자(merchant_id NULL). */
@Entity
@Table(name = "staff_account")
public class StaffAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "merchant_id")
    private Long merchantId;

    @Column(name = "role", nullable = false, length = 10)
    private String role;

    @Column(name = "login_id", nullable = false, length = 50)
    private String loginId;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Column(name = "password_temporary", nullable = false)
    private boolean passwordTemporary;

    @Column(name = "name", nullable = false, length = 50)
    private String name;

    @Column(name = "status", nullable = false, length = 20)
    private String status = "ACTIVE";

    @Column(name = "failed_login_count", nullable = false)
    private int failedLoginCount;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    protected StaffAccount() {
    }

    public Long getId() {
        return id;
    }

    public Long getMerchantId() {
        return merchantId;
    }

    public String getRole() {
        return role;
    }

    public String getLoginId() {
        return loginId;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public boolean isPasswordTemporary() {
        return passwordTemporary;
    }

    public String getName() {
        return name;
    }

    public String getStatus() {
        return status;
    }

    public boolean isActive() {
        return "ACTIVE".equals(status);
    }

    public int getFailedLoginCount() {
        return failedLoginCount;
    }

    public Instant getLockedUntil() {
        return lockedUntil;
    }

    public void recordLoginSuccess(Instant now) {
        this.failedLoginCount = 0;
        this.lockedUntil = null;
        this.lastLoginAt = now;
    }

    /** B10: 사장님이 초기화한 임시 비밀번호. 로그인 대기도 같이 풀어 바로 로그인할 수 있게 한다. */
    public void issueTemporaryPassword(String passwordHash) {
        this.passwordHash = passwordHash;
        this.passwordTemporary = true;
        this.failedLoginCount = 0;
        this.lockedUntil = null;
    }

    /** B10: 본인이 직접 바꾼 비밀번호. 임시 표시를 지운다. */
    public void changePassword(String passwordHash) {
        this.passwordHash = passwordHash;
        this.passwordTemporary = false;
        this.failedLoginCount = 0;
        this.lockedUntil = null;
    }

    public void recordLoginFailure(Instant lockedUntil) {
        this.failedLoginCount = this.failedLoginCount + 1;
        if (lockedUntil != null) {
            this.lockedUntil = lockedUntil;
        }
    }
}
