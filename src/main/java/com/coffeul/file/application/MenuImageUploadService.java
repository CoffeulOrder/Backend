package com.coffeul.file.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.StaffCredentialPort;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.file.api.FileErrorCode;
import com.coffeul.file.api.MenuImageKeys;
import com.coffeul.store.api.StoreAccessPolicy;
import com.coffeul.store.api.StoreErrorCode;
import com.coffeul.store.api.StoreQueryApi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** B22 메뉴 사진 업로드. 권한 확인 → 형식 · 크기 확인 → 새 키로 저장. DB는 건드리지 않는다. */
@Service
public class MenuImageUploadService {

    private static final Logger log = LoggerFactory.getLogger(MenuImageUploadService.class);

    private final StoreQueryApi storeQueryApi;
    private final StoreAccessPolicy storeAccessPolicy;
    private final StaffCredentialPort staffCredentialPort;
    private final MenuImageStorage storage;
    private final long maxImageBytes;
    private final String cdnBaseUrl;

    public MenuImageUploadService(StoreQueryApi storeQueryApi,
                                  StoreAccessPolicy storeAccessPolicy,
                                  StaffCredentialPort staffCredentialPort,
                                  MenuImageStorage storage,
                                  @Value("${coffeul.file.max-image-bytes:5242880}") long maxImageBytes,
                                  @Value("${coffeul.cdn.base-url:}") String cdnBaseUrl) {
        this.storeQueryApi = storeQueryApi;
        this.storeAccessPolicy = storeAccessPolicy;
        this.staffCredentialPort = staffCredentialPort;
        this.storage = storage;
        this.maxImageBytes = maxImageBytes;
        this.cdnBaseUrl = cdnBaseUrl;
    }

    public UploadedMenuImage upload(AuthUser authUser, Long storeId, byte[] content) {
        if (authUser.type() != AuthUser.SubjectType.STAFF) {
            throw new BusinessException(CommonErrorCode.FORBIDDEN);
        }
        // 토큰 발급 후 계정 정지·삭제·역할/사업자 변경이 있었으면 저장 전에 거절한다.
        var current = staffCredentialPort.findById(authUser.id())
                .orElseThrow(() -> new BusinessException(StoreErrorCode.FORBIDDEN));
        if (!current.active() || !Objects.equals(current.role(), authUser.role().name())
                || !Objects.equals(current.merchantId(), authUser.merchantId())) {
            throw new BusinessException(StoreErrorCode.FORBIDDEN);
        }
        if (storeQueryApi.findById(storeId).isEmpty()) {
            throw new BusinessException(StoreErrorCode.NOT_FOUND);
        }
        storeAccessPolicy.check(authUser, storeId);

        if (content == null || content.length == 0) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED, CommonErrorCode.VALIDATION_FAILED.message(),
                    List.of(new ApiResponse.FieldError("file", "사진 파일을 보내주세요.")));
        }
        if (content.length > maxImageBytes) {
            throw new BusinessException(FileErrorCode.TOO_LARGE);
        }
        ImageType type = ImageType.detect(content)
                .orElseThrow(() -> new BusinessException(FileErrorCode.UNSUPPORTED_IMAGE));

        String key = MenuImageKeys.of(storeId, UUID.randomUUID().toString(), type.extension());
        try {
            storage.store(key, content, type.contentType());
        } catch (MenuImageStorageException ex) {
            log.error("메뉴 사진 저장 실패 storeId={} key={}", storeId, key, ex);
            throw new BusinessException(FileErrorCode.STORAGE_FAILED);
        }
        // 주소 조립은 고객 메뉴 조회(MenuQueryService.imageUrlOf)와 같은 규칙이다.
        return new UploadedMenuImage(key, cdnBaseUrl + "/" + key);
    }

    public record UploadedMenuImage(String imageKey, String imageUrl) {
    }
}
