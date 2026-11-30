package com.coffeul.file.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.StaffCredentialPort;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.error.ErrorCode;
import com.coffeul.file.api.FileErrorCode;
import com.coffeul.file.api.MenuImageKeys;
import com.coffeul.store.api.StoreAccessPolicy;
import com.coffeul.store.api.StoreErrorCode;
import com.coffeul.store.api.StoreQueryApi;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 업로드 판단 순서와 결과. 권한 · 매장 조회는 다른 모듈의 포트라 가짜로 바꾼다. */
class MenuImageUploadServiceTest {

    private static final long STORE_ID = 7L;
    private static final AuthUser STAFF = new AuthUser(1L, AuthUser.SubjectType.STAFF, AuthUser.Role.STAFF, null, 3L);
    private static final AuthUser CUSTOMER = new AuthUser(2L, AuthUser.SubjectType.MEMBER, AuthUser.Role.CUSTOMER, 5L, null);

    private final List<Stored> stored = new ArrayList<>();
    private boolean storeExists = true;
    private boolean accessAllowed = true;
    private boolean storageBroken = false;

    private record Stored(String key, byte[] content, String contentType) {
    }

    private MenuImageUploadService service() {
        StoreQueryApi storeQueryApi = mock(StoreQueryApi.class);
        when(storeQueryApi.findById(any())).thenAnswer(call ->
                storeExists ? Optional.of(mock(com.coffeul.store.api.StoreView.class)) : Optional.empty());
        StoreAccessPolicy policy = (authUser, storeId) -> {
            if (!accessAllowed) {
                throw new BusinessException(StoreErrorCode.FORBIDDEN);
            }
        };
        StaffCredentialPort staffCredentialPort = mock(StaffCredentialPort.class);
        when(staffCredentialPort.findById(STAFF.id())).thenReturn(Optional.of(
                new StaffCredentialPort.StaffCredential(STAFF.id(), "STAFF", STAFF.merchantId(),
                        "직원", "", true, 0, null)));
        MenuImageStorage storage = (key, content, contentType) -> {
            if (storageBroken) {
                throw new MenuImageStorageException("저장소 장애", new RuntimeException("boom"));
            }
            stored.add(new Stored(key, content, contentType));
        };
        return new MenuImageUploadService(storeQueryApi, policy, staffCredentialPort, storage, 1024, "https://cdn.test");
    }

    @Test
    void 올리면_매장_키로_저장하고_키와_주소를_돌려준다() {
        byte[] image = TestImages.png();

        MenuImageUploadService.UploadedMenuImage result = service().upload(STAFF, STORE_ID, image);

        assertThat(stored).hasSize(1);
        assertThat(stored.get(0).key()).isEqualTo(result.imageKey());
        assertThat(stored.get(0).content()).isEqualTo(image);
        assertThat(stored.get(0).contentType()).isEqualTo("image/png");
        assertThat(MenuImageKeys.belongsToStore(result.imageKey(), STORE_ID)).isTrue();
        assertThat(result.imageKey()).endsWith(".png");
        assertThat(result.imageUrl()).isEqualTo("https://cdn.test/" + result.imageKey());
    }

    @Test
    void 같은_사진을_두_번_올려도_키가_다르다() {
        MenuImageUploadService service = service();

        String first = service.upload(STAFF, STORE_ID, TestImages.jpeg()).imageKey();
        String second = service.upload(STAFF, STORE_ID, TestImages.jpeg()).imageKey();

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void 고객_토큰은_C003이고_저장하지_않는다() {
        assertFails(CommonErrorCode.FORBIDDEN, () -> service().upload(CUSTOMER, STORE_ID, TestImages.jpeg()));
    }

    @Test
    void 없는_매장은_ST001이다() {
        storeExists = false;
        assertFails(StoreErrorCode.NOT_FOUND, () -> service().upload(STAFF, STORE_ID, TestImages.jpeg()));
    }

    @Test
    void 배정되지_않은_매장은_AUTH_004다() {
        accessAllowed = false;
        assertFails(StoreErrorCode.FORBIDDEN, () -> service().upload(STAFF, STORE_ID, TestImages.jpeg()));
    }

    @Test
    void 권한이_없으면_파일이_잘못돼도_권한_오류가_먼저다() {
        accessAllowed = false;
        assertFails(StoreErrorCode.FORBIDDEN, () -> service().upload(STAFF, STORE_ID, TestImages.gif()));
    }

    @Test
    void 파일이_없거나_비어_있으면_C001이다() {
        assertFails(CommonErrorCode.VALIDATION_FAILED, () -> service().upload(STAFF, STORE_ID, null));
        assertFails(CommonErrorCode.VALIDATION_FAILED, () -> service().upload(STAFF, STORE_ID, new byte[0]));
    }

    @Test
    void 한도를_넘으면_FL002다() {
        assertFails(FileErrorCode.TOO_LARGE, () -> service().upload(STAFF, STORE_ID, TestImages.jpegOfSize(1025)));
    }

    @Test
    void 한도와_같은_크기는_받는다() {
        service().upload(STAFF, STORE_ID, TestImages.jpegOfSize(1024));
        assertThat(stored).hasSize(1);
    }

    @Test
    void 받지_않는_형식은_FL001이다() {
        assertFails(FileErrorCode.UNSUPPORTED_IMAGE, () -> service().upload(STAFF, STORE_ID, TestImages.gif()));
    }

    @Test
    void 저장소가_실패하면_FL003이다() {
        storageBroken = true;
        assertFails(FileErrorCode.STORAGE_FAILED, () -> service().upload(STAFF, STORE_ID, TestImages.jpeg()));
    }

    private void assertFails(ErrorCode expected, Runnable call) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.errorCode()).isEqualTo(expected));
        assertThat(stored).isEmpty();
    }
}
