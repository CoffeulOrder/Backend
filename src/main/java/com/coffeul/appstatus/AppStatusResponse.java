package com.coffeul.appstatus;

import java.time.OffsetDateTime;

/**
 * @param version    app · platform을 둘 다 보냈을 때만 채운다. 아니면 null.
 * @param serverTime 앱이 남은 점검 시간을 계산할 때 기기 시계 대신 쓰는 서버 시각.
 */
public record AppStatusResponse(Maintenance maintenance, Version version, OffsetDateTime serverTime) {

    public record Maintenance(boolean active, String message, OffsetDateTime endsAt) {
    }

    /**
     * @param minimum        최소 버전. 설정이 없으면 null.
     * @param updateRequired 요청의 version이 minimum보다 낮으면 true. version을 안 보냈으면 null(앱이 직접 비교).
     */
    public record Version(String minimum, Boolean updateRequired) {
    }
}
