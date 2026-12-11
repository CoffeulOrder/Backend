package com.coffeul.store.domain;

import com.coffeul.store.api.PickupHoldPolicy;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.DynamicUpdate;

import java.math.BigDecimal;
import java.time.Instant;

/** schema.sql `store` 테이블 매핑. */
@Entity
@Table(name = "store")
@DynamicUpdate
public class Store {

    public static final String STATUS_OPEN = "OPEN";
    public static final String STATUS_PAUSED = "PAUSED";
    public static final String STATUS_CLOSED = "CLOSED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "merchant_id", nullable = false)
    private Long merchantId;

    @Column(name = "school_id", nullable = false)
    private Long schoolId;

    @Column(name = "name", nullable = false, length = 50)
    private String name;

    @Column(name = "location")
    private String location;

    @Column(name = "latitude", precision = 10, scale = 7)
    private BigDecimal latitude;

    @Column(name = "longitude", precision = 10, scale = 7)
    private BigDecimal longitude;

    @Column(name = "status", nullable = false, length = 10)
    private String status;

    @Column(name = "app_review", nullable = false, updatable = false)
    private boolean appReview;

    @Column(name = "notice", length = 500)
    private String notice;

    @Column(name = "pickup_hold_minutes", nullable = false)
    private int pickupHoldMinutes = PickupHoldPolicy.DEFAULT_MINUTES;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    protected Store() {
    }

    public Long getId() {
        return id;
    }

    public Long getMerchantId() {
        return merchantId;
    }

    public Long getSchoolId() {
        return schoolId;
    }

    public String getName() {
        return name;
    }

    public String getLocation() {
        return location;
    }

    public BigDecimal getLatitude() {
        return latitude;
    }

    public BigDecimal getLongitude() {
        return longitude;
    }

    public String getStatus() {
        return status;
    }

    public boolean isAppReview() {
        return appReview;
    }

    public String getNotice() {
        return notice;
    }

    public int getPickupHoldMinutes() {
        return pickupHoldMinutes;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void changePickupHoldMinutes(int minutes) {
        this.pickupHoldMinutes = minutes;
    }

    public boolean isOpen() {
        return "OPEN".equals(status);
    }

    /** MS-8: OPEN·PAUSED·CLOSED는 서로 자유롭게 오간다(단방향 전이 제약 없음) — 값 검증은 application 계층이 한다. */
    public void changeStatus(String status) {
        this.status = status;
    }
}
