package com.coffeul.appstatus;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/**
 * 점검 안내와 앱별 최소 버전 (coffeul.app.*). 비워 두면 "점검 아님 · 최소 버전 없음"이다.
 * 값이 잘못되면(시각 · 버전 형식) 서버가 뜨지 않는다 — 잘못된 점검 안내가 조용히 나가는 것보다 배포가 실패하는 편이 낫다.
 */
@ConfigurationProperties(prefix = "coffeul.app")
public record AppStatusProperties(Maintenance maintenance, MinimumVersions minimumVersions) {

    public AppStatusProperties {
        maintenance = maintenance != null ? maintenance : new Maintenance(false, null, null);
        minimumVersions = minimumVersions != null ? minimumVersions : new MinimumVersions(null, null, null, null);
    }

    /**
     * @param active  true면 앱이 점검 화면을 띄운다. 서버가 다른 API를 막지는 않는다.
     * @param message 점검 화면에 보여줄 문구. 비우면 앱 기본 문구를 쓴다.
     * @param endsAt  끝나는 예정 시각(ISO-8601, 예: 2026-12-01T06:00:00+09:00). 안내용이며 지나도 자동으로 꺼지지 않는다.
     */
    public record Maintenance(boolean active, String message, String endsAt) {

        public Maintenance {
            message = blankToNull(message);
            endsAt = blankToNull(endsAt);
            if (endsAt != null) {
                try {
                    OffsetDateTime.parse(endsAt);
                } catch (DateTimeParseException ex) {
                    throw new IllegalArgumentException("coffeul.app.maintenance.ends-at 형식이 잘못됐다(예: 2026-12-01T06:00:00+09:00)");
                }
            }
        }

        OffsetDateTime endsAtTime() {
            return endsAt == null ? null : OffsetDateTime.parse(endsAt);
        }
    }

    /** 이 버전보다 낮은 앱은 업데이트해야 쓸 수 있다. 비우면 강제 업데이트가 없다. */
    public record MinimumVersions(String customerAndroid, String customerIos, String staffAndroid, String staffIos) {

        public MinimumVersions {
            customerAndroid = checked("customer-android", customerAndroid);
            customerIos = checked("customer-ios", customerIos);
            staffAndroid = checked("staff-android", staffAndroid);
            staffIos = checked("staff-ios", staffIos);
        }

        private static String checked(String key, String value) {
            String version = blankToNull(value);
            if (version != null && AppVersion.parse(version).isEmpty()) {
                throw new IllegalArgumentException("coffeul.app.minimum-versions." + key + " 형식이 잘못됐다(예: 1.2.0)");
            }
            return version;
        }

        String of(AppStatusController.App app, AppStatusController.Platform platform) {
            return switch (app) {
                case CUSTOMER -> platform == AppStatusController.Platform.ANDROID ? customerAndroid : customerIos;
                case STAFF -> platform == AppStatusController.Platform.ANDROID ? staffAndroid : staffIos;
            };
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
