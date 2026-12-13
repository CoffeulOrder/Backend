package com.coffeul.menu.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** schema.sql `option_group` 테이블 매핑. */
@Entity
@Table(name = "option_group")
public class OptionGroup {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "menu_item_id", nullable = false)
    private Long menuItemId;

    @Column(name = "name", nullable = false, length = 30)
    private String name;

    @Column(name = "option_type", nullable = false, length = 20)
    private String optionType;

    @Column(name = "is_required", nullable = false)
    private boolean required = true;

    @Column(name = "min_select", nullable = false)
    private byte minSelect = 1;

    @Column(name = "max_select", nullable = false)
    private byte maxSelect = 1;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    /** 점주가 제거한 시각. 행은 주문 FK 때문에 남는다. */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    protected OptionGroup() {
    }

    public static OptionGroup create(Long menuItemId, String name, String optionType, boolean required,
                                     int maxSelect, int sortOrder) {
        OptionGroup group = new OptionGroup();
        group.menuItemId = menuItemId;
        group.name = name;
        group.optionType = optionType;
        group.change(required, maxSelect, sortOrder);
        return group;
    }

    /** 필수면 최소 1개, 아니면 0개를 고르게 하고 최대 선택 수와 순서를 정한다. */
    public void change(boolean required, int maxSelect, int sortOrder) {
        this.required = required;
        this.minSelect = (byte) (required ? 1 : 0);
        this.maxSelect = (byte) maxSelect;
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

    public Long getMenuItemId() {
        return menuItemId;
    }

    public String getName() {
        return name;
    }

    public String getOptionType() {
        return optionType;
    }

    public boolean isRequired() {
        return required;
    }

    public int getMinSelect() {
        return minSelect;
    }

    public int getMaxSelect() {
        return maxSelect;
    }

    public int getSortOrder() {
        return sortOrder;
    }
}
