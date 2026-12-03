package com.coffeul.store.application;

import com.coffeul.auth.api.AuthUser;
import com.coffeul.auth.api.StaffCredentialPort;
import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.store.api.StoreAccessPolicy;
import com.coffeul.store.api.StoreErrorCode;
import com.coffeul.store.api.StorePinErrorCode;
import com.coffeul.store.api.StorePinVerificationPort;
import com.coffeul.store.application.StorePinProofCodec.Proof;
import com.coffeul.store.domain.StorePin;
import com.coffeul.store.infrastructure.StorePinRepository;
import com.coffeul.store.infrastructure.StoreRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * B12 매장 공용 PIN(2차 비밀번호). 매장마다 하나이고 사장님과 그 매장에 배정된 직원이 같이 쓴다.
 * <ul>
 *   <li>설정·변경(초기화)은 그 매장의 사장님만 한다. 이전 PIN을 묻지 않는다 — 사장님 로그인이 이미 본인 확인이다.</li>
 *   <li>PIN을 확인하면 그 계정·매장·기능 범위에만 통하는 증명을 짧게 발급한다.</li>
 *   <li>PIN을 바꾸면 이전에 발급한 증명은 모두 통과하지 못한다.</li>
 *   <li>연속 실패 잠금은 두지 않는다(12/3 합의). 태블릿 하나를 여러 사람이 쓰는 매장에서 한 사람의 실수로 모두가 막히지 않게 한다.</li>
 * </ul>
 */
@Service
public class StorePinService implements StorePinVerificationPort {

    private final StoreRepository stores;
    private final StorePinRepository pins;
    private final StaffCredentialPort staffAccounts;
    private final StoreAccessPolicy access;
    private final PasswordEncoder passwordEncoder;
    private final StorePinProofCodec codec;
    private final Clock clock;
    private final Duration proofTtl;
    private final Pattern pinFormat;
    private final String pinFormatMessage;

    public StorePinService(StoreRepository stores, StorePinRepository pins, StaffCredentialPort staffAccounts,
                           StoreAccessPolicy access, PasswordEncoder passwordEncoder, StorePinProofCodec codec,
                           ObjectProvider<Clock> clocks,
                           @Value("${coffeul.store.pin.proof-ttl-minutes:10}") long proofTtlMinutes,
                           @Value("${coffeul.store.pin.min-length:4}") int minLength,
                           @Value("${coffeul.store.pin.max-length:6}") int maxLength) {
        if (proofTtlMinutes <= 0 || minLength < 4 || maxLength < minLength || maxLength > 12) {
            throw new IllegalArgumentException("coffeul.store.pin 설정이 올바르지 않다.");
        }
        this.stores = stores;
        this.pins = pins;
        this.staffAccounts = staffAccounts;
        this.access = access;
        this.passwordEncoder = passwordEncoder;
        this.codec = codec;
        // 운영에는 Clock 빈이 없다. 시각을 고정하는 테스트만 빈을 넣는다.
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.proofTtl = Duration.ofMinutes(proofTtlMinutes);
        this.pinFormat = Pattern.compile("\\d{" + minLength + "," + maxLength + "}");
        this.pinFormatMessage = minLength == maxLength
                ? "매장 2차 비밀번호는 숫자 " + minLength + "자리로 입력해주세요."
                : "매장 2차 비밀번호는 숫자 " + minLength + "~" + maxLength + "자리로 입력해주세요.";
    }

    public record Status(boolean configured, Instant updatedAt) {
    }

    public record IssuedProof(String proof, Scope scope, Instant expiresAt) {
    }

    /** 이 매장에 PIN이 설정돼 있는지. 사장님과 배정 직원이 본다. */
    @Transactional(readOnly = true)
    public Status status(AuthUser actor, Long storeId) {
        requireStaff(actor, false);
        requireStore(storeId);
        checkCurrentAccount(actor, storeId);
        return pins.findById(storeId).map(pin -> new Status(true, pin.getUpdatedAt()))
                .orElseGet(() -> new Status(false, null));
    }

    /** 사장님이 PIN을 처음 설정하거나 새 값으로 바꾼다. 바꾸면 이전 증명은 폐기된다. */
    @Transactional
    public Status set(AuthUser actor, Long storeId, String pin) {
        requireStaff(actor, true);
        // 매장 행을 잠가 처음 설정하는 두 요청이 겹쳐도 한 줄만 생기게 한다.
        stores.findByIdForUpdate(storeId).orElseThrow(() -> new BusinessException(StoreErrorCode.NOT_FOUND));
        checkCurrentAccount(actor, storeId);
        if (pin == null || !pinFormat.matcher(pin).matches()) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED, pinFormatMessage);
        }
        Instant now = clock.instant();
        String hash = passwordEncoder.encode(pin);
        StorePin saved = pins.findById(storeId).map(existing -> {
            existing.change(hash, actor.id(), now);
            return existing;
        }).orElseGet(() -> pins.save(new StorePin(storeId, hash, actor.id(), now)));
        return new Status(true, saved.getUpdatedAt());
    }

    /** PIN을 확인하고 이 계정·매장·기능 범위에만 통하는 증명을 발급한다. */
    @Transactional(readOnly = true)
    public IssuedProof issueProof(AuthUser actor, Long storeId, Scope scope, String pin) {
        requireStaff(actor, false);
        requireStore(storeId);
        checkCurrentAccount(actor, storeId);
        if (scope == null) {
            throw new BusinessException(CommonErrorCode.VALIDATION_FAILED, "어떤 기능에 쓸 확인인지 보내주세요.");
        }
        StorePin stored = pins.findById(storeId)
                .orElseThrow(() -> new BusinessException(StorePinAccessErrorCode.NOT_CONFIGURED));
        if (pin == null || !pinFormat.matcher(pin).matches() || !passwordEncoder.matches(pin, stored.getPinHash())) {
            throw new BusinessException(StorePinAccessErrorCode.WRONG_PIN);
        }
        Instant expiresAt = clock.instant().plus(proofTtl);
        String proof = codec.encode(new Proof(actor.id(), storeId, scope, stored.getPinVersion(), expiresAt));
        return new IssuedProof(proof, scope, expiresAt);
    }

    @Override
    @Transactional(readOnly = true)
    public void requireProof(AuthUser actor, Long storeId, Scope scope, String proof) {
        Proof decoded = codec.decode(proof).orElseThrow(() -> new BusinessException(StorePinErrorCode.INVALID_PROOF));
        boolean sameTarget = actor != null && actor.type() == AuthUser.SubjectType.STAFF
                && Objects.equals(actor.id(), decoded.accountId())
                && Objects.equals(storeId, decoded.storeId())
                && scope == decoded.scope();
        if (!sameTarget || !decoded.expiresAt().isAfter(clock.instant())) {
            throw new BusinessException(StorePinErrorCode.INVALID_PROOF);
        }
        int currentVersion = pins.findById(storeId).map(StorePin::getPinVersion).orElse(0);
        if (currentVersion != decoded.pinVersion()) {
            throw new BusinessException(StorePinErrorCode.INVALID_PROOF);
        }
    }

    private void requireStaff(AuthUser actor, boolean ownerOnly) {
        if (actor.type() != AuthUser.SubjectType.STAFF || (actor.role() != AuthUser.Role.OWNER
                && (ownerOnly || actor.role() != AuthUser.Role.STAFF))) {
            throw new BusinessException(StoreErrorCode.FORBIDDEN);
        }
    }

    private void requireStore(Long storeId) {
        if (!stores.existsById(storeId)) {
            throw new BusinessException(StoreErrorCode.NOT_FOUND);
        }
    }

    /** 토큰을 받은 뒤 정지·역할 변경·사업자 변경이 있었으면 막는다. */
    private void checkCurrentAccount(AuthUser actor, Long storeId) {
        staffAccounts.findById(actor.id())
                .filter(account -> account.active() && account.role().equals(actor.role().name())
                        && Objects.equals(account.merchantId(), actor.merchantId()))
                .orElseThrow(() -> new BusinessException(StoreErrorCode.FORBIDDEN));
        access.check(actor, storeId);
    }
}
