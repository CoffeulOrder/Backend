package com.coffeul.store.presentation;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.store.api.StorePinVerificationPort.Scope;
import com.coffeul.store.application.StorePinService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/** B12 매장 공용 PIN(2차 비밀번호) 설정 · 확인. 계약은 docs/STORE_PIN_API.md. */
@RestController
@RequestMapping("/api/v1/staff/stores/{storeId}/pin")
public class StorePinController {

    private static final ZoneOffset KST = ZoneOffset.of("+09:00");

    private final StorePinService pins;

    public StorePinController(StorePinService pins) {
        this.pins = pins;
    }

    public record SetRequest(@NotBlank String pin) {
    }

    public record ProofRequest(@NotBlank String pin, @NotNull Scope scope) {
    }

    public record StatusResponse(boolean configured, OffsetDateTime updatedAt) {
        static StatusResponse from(StorePinService.Status status) {
            return new StatusResponse(status.configured(), toKst(status.updatedAt()));
        }
    }

    public record ProofResponse(String proof, Scope scope, OffsetDateTime expiresAt) {
    }

    @GetMapping
    public ApiResponse<StatusResponse> status(AuthUser staff, @PathVariable Long storeId) {
        return ApiResponse.success("매장 2차 비밀번호 설정 여부를 불러왔어요.",
                StatusResponse.from(pins.status(staff, storeId)));
    }

    @PutMapping
    public ApiResponse<StatusResponse> set(AuthUser staff, @PathVariable Long storeId,
                                           @RequestBody @Valid SetRequest request) {
        return ApiResponse.success("매장 2차 비밀번호를 저장했어요.",
                StatusResponse.from(pins.set(staff, storeId, request.pin())));
    }

    @PostMapping("/proofs")
    public ResponseEntity<ApiResponse<ProofResponse>> issueProof(
            AuthUser staff, @PathVariable Long storeId, @RequestBody @Valid ProofRequest request) {
        var issued = pins.issueProof(staff, storeId, request.scope(), request.pin());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("매장 2차 비밀번호를 확인했어요.",
                        new ProofResponse(issued.proof(), issued.scope(), toKst(issued.expiresAt()))));
    }

    private static OffsetDateTime toKst(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, KST);
    }
}
