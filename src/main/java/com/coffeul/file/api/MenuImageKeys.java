package com.coffeul.file.api;

import java.util.regex.Pattern;

/**
 * 메뉴 사진 키 규칙: {@code menus/{storeId}/{uuid}.{jpg|png|webp}}.
 * 키에 매장 ID가 들어 있어서, 메뉴 등록 · 수정 API는 받은 키가 그 매장에서 올린 것인지 DB 조회 없이 확인할 수 있다.
 */
public final class MenuImageKeys {

    private static final Pattern FORMAT = Pattern.compile(
            "^menus/(\\d+)/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(jpg|png|webp)$");

    private MenuImageKeys() {
    }

    public static String of(long storeId, String uuid, String extension) {
        return "menus/" + storeId + "/" + uuid + "." + extension;
    }

    /** 이 매장에서 올린 메뉴 사진 키인가. 다른 매장 키 · 임의 문자열 · 경로 조작은 false. */
    public static boolean belongsToStore(String key, long storeId) {
        if (key == null) {
            return false;
        }
        var matcher = FORMAT.matcher(key);
        return matcher.matches() && matcher.group(1).equals(Long.toString(storeId));
    }
}
