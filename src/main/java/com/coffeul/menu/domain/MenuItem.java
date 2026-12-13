package com.coffeul.menu.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** schema.sql `menu_item` 테이블 매핑 (일부 컬럼만 — 기준 구현 범위). */
@Entity
@Table(name = "menu_item")
public class MenuItem {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_HIDDEN = "HIDDEN";
    /** 점주가 지운 메뉴. 행은 남지만(주문 FK) 어디에도 보이지 않고, 복구하면 pre_delete_status로 돌아간다. */
    public static final String STATUS_DELETED = "DELETED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "name", nullable = false, length = 50)
    private String name;

    @Column(name = "description", length = 255)
    private String description;

    @Column(name = "base_price", nullable = false)
    private int basePrice;

    @Column(name = "image_key", length = 255)
    private String imageKey;

    @Column(name = "is_sold_out", nullable = false)
    private boolean soldOut;

    @Column(name = "sold_out_until")
    private Instant soldOutUntil;

    @Column(name = "status", nullable = false, length = 10)
    private String status = STATUS_ACTIVE;

    @Column(name = "pre_delete_status", length = 10)
    private String preDeleteStatus;

    @Column(name = "is_new", nullable = false)
    private boolean isNew;

    @Column(name = "is_event", nullable = false)
    private boolean event;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    protected MenuItem() {
    }

    /** 점주 앱이 새로 만드는 메뉴. 신메뉴·이벤트 표시는 끈 채로 시작한다. */
    public static MenuItem create(Long storeId, String name, String description, int basePrice, String imageKey,
                                  boolean visible, int sortOrder) {
        MenuItem menu = new MenuItem();
        menu.storeId = storeId;
        menu.sortOrder = sortOrder;
        menu.status = visible ? STATUS_ACTIVE : STATUS_HIDDEN;
        menu.edit(name, description, basePrice, imageKey);
        return menu;
    }

    /** 이름·설명·가격·사진을 통째로 바꾼다. 품절·정렬·공개 상태는 건드리지 않는다. */
    public void edit(String name, String description, int basePrice, String imageKey) {
        this.name = name;
        this.description = description;
        this.basePrice = basePrice;
        this.imageKey = imageKey;
    }

    public void changeVisibility(boolean visible) {
        if (isDeleted()) {
            throw new IllegalStateException("삭제된 메뉴의 공개 상태는 바꿀 수 없다.");
        }
        this.status = visible ? STATUS_ACTIVE : STATUS_HIDDEN;
    }

    public boolean isDeleted() {
        return STATUS_DELETED.equals(status);
    }

    public void markDeleted() {
        if (isDeleted()) {
            return;
        }
        this.preDeleteStatus = status;
        this.status = STATUS_DELETED;
    }

    /** 삭제 직전 상태로 되돌린다. 기록이 없으면(마이그레이션 이전 행) 고객에게 바로 보이지 않게 HIDDEN으로 둔다. */
    public void restore() {
        if (!isDeleted()) {
            throw new IllegalStateException("삭제된 메뉴만 복구할 수 있다.");
        }
        this.status = preDeleteStatus == null ? STATUS_HIDDEN : preDeleteStatus;
        this.preDeleteStatus = null;
    }

    public Long getId() {
        return id;
    }

    public Long getStoreId() {
        return storeId;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public int getBasePrice() {
        return basePrice;
    }

    public String getImageKey() {
        return imageKey;
    }

    public boolean isSoldOut(Instant now) {
        return soldOut && (soldOutUntil == null || now.isBefore(soldOutUntil));
    }

    public void changeSoldOut(boolean soldOut, Instant soldOutUntil) {
        this.soldOut = soldOut;
        this.soldOutUntil = soldOut ? soldOutUntil : null;
    }

    public String getStatus() {
        return status;
    }

    public boolean isNew() {
        return isNew;
    }

    public boolean isEvent() {
        return event;
    }

    public int getSortOrder() {
        return sortOrder;
    }

    public String getPreDeleteStatus() {
        return preDeleteStatus;
    }
}
