package com.coffeul.store.domain;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.LocalTime;

/** schema.sql `store_business_hour` 테이블 매핑. 표시용 — 주문 가능 여부는 Store.status가 기준(REQ-ST-005). */
@Entity
@Table(name = "store_business_hour")
public class StoreBusinessHour {

    @EmbeddedId
    private StoreBusinessHourId id;

    @Column(name = "open_time")
    private LocalTime openTime;

    @Column(name = "close_time")
    private LocalTime closeTime;

    @Column(name = "last_order_time")
    private LocalTime lastOrderTime;

    @Column(name = "is_closed", nullable = false)
    private boolean closed;

    protected StoreBusinessHour() {
    }

    public StoreBusinessHour(Long storeId, int dayOfWeek) {
        this.id = new StoreBusinessHourId(storeId, dayOfWeek);
    }

    public void changeHours(LocalTime openTime, LocalTime closeTime, LocalTime lastOrderTime, boolean closed) {
        this.openTime = openTime;
        this.closeTime = closeTime;
        this.lastOrderTime = lastOrderTime;
        this.closed = closed;
    }

    public Long getStoreId() {
        return id.getStoreId();
    }

    public int getDayOfWeek() {
        return id.getDayOfWeek();
    }

    public LocalTime getOpenTime() {
        return openTime;
    }

    public LocalTime getCloseTime() {
        return closeTime;
    }

    public LocalTime getLastOrderTime() {
        return lastOrderTime;
    }

    public boolean isClosed() {
        return closed;
    }
}
