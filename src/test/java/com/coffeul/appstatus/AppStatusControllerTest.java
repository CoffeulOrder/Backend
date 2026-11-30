package com.coffeul.appstatus;

import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 설정값에 따른 응답. Spring 없이 컨트롤러만 만든다 — 설정 조합마다 컨텍스트를 새로 띄우지 않으려고. */
class AppStatusControllerTest {

    private static AppStatusController controllerWith(AppStatusProperties.Maintenance maintenance,
                                                      AppStatusProperties.MinimumVersions versions) {
        return new AppStatusController(new AppStatusProperties(maintenance, versions));
    }

    private static final AppStatusProperties.MinimumVersions VERSIONS =
            new AppStatusProperties.MinimumVersions("1.2.0", "1.3.0", "2.0.0", null);

    @Test
    void 설정이_없으면_점검_아님이고_버전_정보는_비어_있다() {
        AppStatusResponse data = new AppStatusController(new AppStatusProperties(null, null))
                .status(null, null, null).data();

        assertThat(data.maintenance().active()).isFalse();
        assertThat(data.maintenance().message()).isNull();
        assertThat(data.maintenance().endsAt()).isNull();
        assertThat(data.version()).isNull();
        assertThat(data.serverTime()).isNotNull();
    }

    @Test
    void 점검_중이면_문구와_끝나는_시각을_돌려준다() {
        AppStatusResponse data = controllerWith(
                new AppStatusProperties.Maintenance(true, " 서버 점검 중이에요. ", "2026-12-01T06:00:00+09:00"), VERSIONS)
                .status(null, null, null).data();

        assertThat(data.maintenance().active()).isTrue();
        assertThat(data.maintenance().message()).isEqualTo("서버 점검 중이에요.");
        assertThat(data.maintenance().endsAt()).isEqualTo(OffsetDateTime.parse("2026-12-01T06:00:00+09:00"));
    }

    @Test
    void 앱과_플랫폼에_맞는_최소_버전을_고른다() {
        AppStatusController controller = controllerWith(null, VERSIONS);

        assertThat(controller.status("CUSTOMER", "ANDROID", null).data().version().minimum()).isEqualTo("1.2.0");
        assertThat(controller.status("customer", "ios", null).data().version().minimum()).isEqualTo("1.3.0");
        assertThat(controller.status("STAFF", "ANDROID", null).data().version().minimum()).isEqualTo("2.0.0");
        assertThat(controller.status("STAFF", "IOS", null).data().version().minimum()).isNull();
    }

    @Test
    void 버전을_안_보내면_업데이트_여부는_판단하지_않는다() {
        assertThat(controllerWith(null, VERSIONS).status("CUSTOMER", "ANDROID", null).data().version().updateRequired())
                .isNull();
    }

    @Test
    void 최소_버전보다_낮으면_업데이트가_필요하다() {
        AppStatusController controller = controllerWith(null, VERSIONS);

        assertThat(controller.status("CUSTOMER", "ANDROID", "1.1.9").data().version().updateRequired()).isTrue();
        assertThat(controller.status("CUSTOMER", "ANDROID", "1.2.0").data().version().updateRequired()).isFalse();
        assertThat(controller.status("CUSTOMER", "ANDROID", "1.10.0").data().version().updateRequired()).isFalse();
    }

    @Test
    void 최소_버전_설정이_없으면_업데이트가_필요하지_않다() {
        assertThat(controllerWith(null, VERSIONS).status("STAFF", "IOS", "0.0.1").data().version().updateRequired())
                .isFalse();
    }

    @Test
    void 잘못된_요청은_C001이다() {
        AppStatusController controller = controllerWith(null, VERSIONS);

        assertValidationFailed(() -> controller.status("WEB", "ANDROID", null));
        assertValidationFailed(() -> controller.status("CUSTOMER", "WINDOWS", null));
        assertValidationFailed(() -> controller.status("CUSTOMER", null, null));
        assertValidationFailed(() -> controller.status(null, "IOS", null));
        assertValidationFailed(() -> controller.status(null, null, "1.0.0"));
        assertValidationFailed(() -> controller.status("CUSTOMER", "ANDROID", "v1"));
    }

    @Test
    void 설정값_형식이_잘못되면_만들_때_실패한다() {
        assertThatThrownBy(() -> new AppStatusProperties.Maintenance(true, null, "내일 6시"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AppStatusProperties.MinimumVersions("latest", null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertValidationFailed(Runnable call) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(CommonErrorCode.VALIDATION_FAILED));
    }
}
