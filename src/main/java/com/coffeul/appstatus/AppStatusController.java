package com.coffeul.appstatus;

import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;

/**
 * B25 서비스 점검 · 앱 최소 버전. 로그인 전에 부르므로 토큰을 받지 않는다.
 * 점검 중이어도 이 API와 다른 API는 그대로 응답한다 — 점검 화면을 띄울지는 앱이 정한다.
 */
@RestController
public class AppStatusController {

    private static final ZoneOffset KST = ZoneOffset.of("+09:00");

    public enum App { CUSTOMER, STAFF }

    public enum Platform { ANDROID, IOS }

    private final AppStatusProperties properties;

    public AppStatusController(AppStatusProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/api/v1/app/status")
    public ApiResponse<AppStatusResponse> status(@RequestParam(required = false) String app,
                                                  @RequestParam(required = false) String platform,
                                                  @RequestParam(required = false) String version) {
        App requestedApp = parse(App.class, "app", app);
        Platform requestedPlatform = parse(Platform.class, "platform", platform);
        if ((requestedApp == null) != (requestedPlatform == null)) {
            throw invalid(requestedApp == null ? "app" : "platform", "app과 platform은 같이 보내야 해요.");
        }
        if (version != null && requestedApp == null) {
            throw invalid("version", "version은 app · platform과 같이 보내야 해요.");
        }

        AppStatusProperties.Maintenance maintenance = properties.maintenance();
        return ApiResponse.success("서비스 상태를 불러왔어요.", new AppStatusResponse(
                new AppStatusResponse.Maintenance(maintenance.active(), maintenance.message(), maintenance.endsAtTime()),
                requestedApp == null ? null : versionOf(requestedApp, requestedPlatform, version),
                OffsetDateTime.now(KST)));
    }

    private AppStatusResponse.Version versionOf(App app, Platform platform, String current) {
        String minimum = properties.minimumVersions().of(app, platform);
        if (current == null) {
            return new AppStatusResponse.Version(minimum, null);
        }
        AppVersion currentVersion = AppVersion.parse(current)
                .orElseThrow(() -> invalid("version", "버전 형식이 올바르지 않아요. 예: 1.2.0"));
        boolean updateRequired = minimum != null
                && currentVersion.compareTo(AppVersion.parse(minimum).orElseThrow()) < 0;
        return new AppStatusResponse.Version(minimum, updateRequired);
    }

    /** 잘못된 값을 Spring 변환에 맡기면 공통 처리기가 500으로 답한다. 직접 읽어 400(C001)으로 돌려준다. */
    private static <E extends Enum<E>> E parse(Class<E> type, String field, String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw invalid(field, "지원하지 않는 값이에요.");
        }
    }

    private static BusinessException invalid(String field, String reason) {
        return new BusinessException(CommonErrorCode.VALIDATION_FAILED, CommonErrorCode.VALIDATION_FAILED.message(),
                List.of(new ApiResponse.FieldError(field, reason)));
    }
}
