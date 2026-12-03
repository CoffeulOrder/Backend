package com.coffeul.store.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** `store_pin` 테이블 매핑. 매장 공용 PIN(B12)의 해시와 버전. */
@Entity
@Table(name = "store_pin")
public class StorePin {

    @Id
    @Column(name = "store_id")
    private Long storeId;

    @Column(name = "pin_hash", nullable = false, length = 100)
    private String pinHash;

    @Column(name = "pin_version", nullable = false)
    private int pinVersion;

    @Column(name = "updated_by", nullable = false)
    private Long updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected StorePin() {
    }

    public StorePin(Long storeId, String pinHash, Long updatedBy, Instant now) {
        this.storeId = storeId;
        this.pinHash = pinHash;
        this.pinVersion = 1;
        this.updatedBy = updatedBy;
        this.updatedAt = now;
    }

    public Long getStoreId() {
        return storeId;
    }

    public String getPinHash() {
        return pinHash;
    }

    public int getPinVersion() {
        return pinVersion;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    /** 새 PIN으로 바꾼다. 버전이 올라가서 이전 PIN으로 받은 증명은 더 이상 통과하지 못한다. */
    public void change(String pinHash, Long updatedBy, Instant now) {
        this.pinHash = pinHash;
        this.pinVersion = this.pinVersion + 1;
        this.updatedBy = updatedBy;
        this.updatedAt = now;
    }
}
