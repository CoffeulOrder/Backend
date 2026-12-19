package com.coffeul.menu.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** schema.sql `option_item` 테이블 매핑. */
@Entity
@Table(name = "option_item")
public class OptionItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "option_group_id", nullable = false)
    private Long optionGroupId;

    @Column(name = "name", nullable = false, length = 30)
    private String name;

    @Column(name = "price_delta", nullable = false)
    private int priceDelta;

    @Column(name = "is_default", nullable = false)
    private boolean isDefault;

    @Column(name = "is_sold_out", nullable = false)
    private boolean soldOut;

    @Column(name = "sold_out_until")
    private Instant soldOutUntil;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    /** 점주가 제거한 시각. 행은 주문 FK 때문에 남는다. */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    protected OptionItem() {
    }

    public static OptionItem create(Long optionGroupId, String name, int priceDelta, int sortOrder) {
        OptionItem item = new OptionItem();
        item.optionGroupId = optionGroupId;
        item.name = name;
        item.change(priceDelta, sortOrder);
        return item;
    }

    /** 추가금과 순서만 바꾼다. 품절·기본 선택 여부는 그대로 둔다. */
    public void change(int priceDelta, int sortOrder) {
        this.priceDelta = priceDelta;
        this.sortOrder = sortOrder;
    }

    public boolean isRetired() {
        return deletedAt != null;
    }

    public void retire(Instant now) {
        if (deletedAt == null) {
            deletedAt = now;
        }
    }

    public void revive() {
        deletedAt = null;
    }

    public Long getId() {
        return id;
    }

    public Long getOptionGroupId() {
        return optionGroupId;
    }

    public String getName() {
        return name;
    }

    public int getPriceDelta() {
        return priceDelta;
    }

    public boolean isDefault() {
        return isDefault;
    }

    public boolean isSoldOut(Instant now) {
        return soldOut && (soldOutUntil == null || now.isBefore(soldOutUntil));
    }

    public void changeSoldOut(boolean soldOut, Instant soldOutUntil) {
        this.soldOut = soldOut;
        this.soldOutUntil = soldOut ? soldOutUntil : null;
    }

    public int getSortOrder() {
        return sortOrder;
    }
}
