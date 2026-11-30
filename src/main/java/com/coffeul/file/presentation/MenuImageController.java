package com.coffeul.file.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.file.api.FileErrorCode;
import com.coffeul.file.application.MenuImageUploadService;
import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/** B22 메뉴 사진 업로드 — 사장님 앱. multipart/form-data의 file 파트 하나를 받는다. */
@RestController
public class MenuImageController {

    private final MenuImageUploadService uploadService;
    private final long maxImageBytes;

    public MenuImageController(MenuImageUploadService uploadService,
                               @org.springframework.beans.factory.annotation.Value("${coffeul.file.max-image-bytes:5242880}")
                               long maxImageBytes) {
        this.uploadService = uploadService;
        this.maxImageBytes = maxImageBytes;
    }

    @PostMapping("/api/v1/staff/stores/{storeId}/menu-images")
    public ApiResponse<MenuImageUploadResponse> upload(@Parameter(hidden = true) AuthUser authUser, @PathVariable Long storeId,
                                                       @RequestPart(value = "file", required = false) MultipartFile file) {
        MenuImageUploadService.UploadedMenuImage uploaded = uploadService.upload(authUser, storeId, bytesOf(file));
        return ApiResponse.success("사진을 올렸어요.",
                new MenuImageUploadResponse(uploaded.imageKey(), uploaded.imageUrl()));
    }

    private byte[] bytesOf(MultipartFile file) {
        if (file == null) {
            return null;
        }
        // 전부 메모리로 읽기 전에 크기부터 본다.
        if (file.getSize() > maxImageBytes) {
            throw new BusinessException(FileErrorCode.TOO_LARGE);
        }
        try {
            return file.getBytes();
        } catch (IOException ex) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED, CommonErrorCode.VALIDATION_FAILED.message(),
                    List.of(new ApiResponse.FieldError("file", "사진 파일을 읽지 못했어요. 다시 올려주세요.")));
        }
    }
}
