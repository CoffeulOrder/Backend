package com.coffeul.file.presentation;

import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.file.api.FileErrorCode;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

import java.util.List;

/**
 * 업로드 요청이 컨트롤러에 닿기 전에 나는 오류(크기 초과 · multipart 형식 아님)를 공통 응답 형식으로 바꾼다.
 * 공통 처리기(GlobalExceptionHandler)는 이 예외들을 모르고 500으로 답하므로 먼저 받는다.
 *
 * <p>multipart 해석은 어느 컨트롤러로 갈지 정해지기 전에 일어나서, 특정 컨트롤러로 범위를 좁히면 이 처리기가 불리지 않는다.
 * 그래서 전역으로 두되 multipart 예외 두 가지만 받는다 — 다른 API의 오류 응답은 바뀌지 않는다.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class FileUploadExceptionHandler {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleTooLarge() {
        return ResponseEntity.status(FileErrorCode.TOO_LARGE.status()).body(ApiResponse.error(FileErrorCode.TOO_LARGE));
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotMultipart() {
        return ResponseEntity.status(CommonErrorCode.VALIDATION_FAILED.status())
                .body(ApiResponse.error(CommonErrorCode.VALIDATION_FAILED, CommonErrorCode.VALIDATION_FAILED.message(),
                        List.of(new ApiResponse.FieldError("file", "multipart/form-data의 file 파트로 사진을 보내주세요."))));
    }
}
