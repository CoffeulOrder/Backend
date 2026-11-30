package com.coffeul.file.api;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class MenuImageKeysTest {

    private static final String UUID_TEXT = "3f2b8c1e-9a4d-4e6f-8b7a-1c2d3e4f5a6b";

    @Test
    void 만든_키는_그_매장의_키로_인정된다() {
        String key = MenuImageKeys.of(12, UUID.randomUUID().toString(), "webp");

        assertThat(key).startsWith("menus/12/").endsWith(".webp");
        assertThat(MenuImageKeys.belongsToStore(key, 12)).isTrue();
    }

    @Test
    void 다른_매장의_키는_인정하지_않는다() {
        assertThat(MenuImageKeys.belongsToStore("menus/12/" + UUID_TEXT + ".jpg", 13)).isFalse();
        // 12가 120의 앞부분이라고 통과하면 안 된다.
        assertThat(MenuImageKeys.belongsToStore("menus/120/" + UUID_TEXT + ".jpg", 12)).isFalse();
    }

    @Test
    void 규칙에_안_맞는_문자열은_인정하지_않는다() {
        assertThat(MenuImageKeys.belongsToStore(null, 12)).isFalse();
        assertThat(MenuImageKeys.belongsToStore("", 12)).isFalse();
        assertThat(MenuImageKeys.belongsToStore("menus/12/../13/" + UUID_TEXT + ".jpg", 12)).isFalse();
        assertThat(MenuImageKeys.belongsToStore("menus/12/photo.jpg", 12)).isFalse();
        assertThat(MenuImageKeys.belongsToStore("menus/12/" + UUID_TEXT + ".gif", 12)).isFalse();
        assertThat(MenuImageKeys.belongsToStore("https://evil.example/menus/12/" + UUID_TEXT + ".jpg", 12)).isFalse();
        assertThat(MenuImageKeys.belongsToStore("menus/12/" + UUID_TEXT + ".jpg\n", 12)).isFalse();
    }
}
