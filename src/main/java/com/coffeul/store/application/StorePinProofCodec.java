package com.coffeul.store.application;

import com.coffeul.store.api.StorePinVerificationPort.Scope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * 매장 PIN 증명을 만들고 읽는다. 서버에 저장하지 않는 서명 토큰이다.
 * <p>내용: 발급받은 계정 · 매장 · 기능 범위 · 발급 당시 PIN 버전 · 만료 시각. HMAC-SHA256으로 서명한다.
 * 서명 키는 JWT 비밀키에서 파생한 별도 키라서, 증명을 access 토큰으로 쓰거나 그 반대로 쓸 수 없다.
 */
@Component
public class StorePinProofCodec {

    private static final String FORMAT = "p1";
    private static final String KEY_CONTEXT = "coffeul.store-pin-proof.v1";
    private static final String ALGORITHM = "HmacSHA256";
    private static final int MAX_LENGTH = 300;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final byte[] key;

    public StorePinProofCodec(@Value("${coffeul.auth.jwt-secret}") String jwtSecret) {
        this.key = hmac(jwtSecret.getBytes(StandardCharsets.UTF_8), KEY_CONTEXT.getBytes(StandardCharsets.UTF_8));
    }

    public record Proof(long accountId, long storeId, Scope scope, int pinVersion, Instant expiresAt) {
    }

    public String encode(Proof proof) {
        String payload = String.join("|", FORMAT, Long.toString(proof.accountId()), Long.toString(proof.storeId()),
                proof.scope().name(), Integer.toString(proof.pinVersion()),
                Long.toString(proof.expiresAt().getEpochSecond()));
        byte[] body = payload.getBytes(StandardCharsets.UTF_8);
        return ENCODER.encodeToString(body) + "." + ENCODER.encodeToString(hmac(key, body));
    }

    /** 서명이 맞는 증명만 돌려준다. 형식이 틀렸거나 위조된 값은 비어 있다. 만료·대상 확인은 호출하는 쪽이 한다. */
    public Optional<Proof> decode(String token) {
        if (token == null || token.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot != token.lastIndexOf('.')) {
            return Optional.empty();
        }
        try {
            byte[] body = DECODER.decode(token.substring(0, dot));
            byte[] signature = DECODER.decode(token.substring(dot + 1));
            if (!MessageDigest.isEqual(hmac(key, body), signature)) {
                return Optional.empty();
            }
            String[] parts = new String(body, StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length != 6 || !FORMAT.equals(parts[0])) {
                return Optional.empty();
            }
            return Optional.of(new Proof(Long.parseLong(parts[1]), Long.parseLong(parts[2]), Scope.valueOf(parts[3]),
                    Integer.parseInt(parts[4]), Instant.ofEpochSecond(Long.parseLong(parts[5]))));
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    private static byte[] hmac(byte[] key, byte[] message) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(key, ALGORITHM));
            return mac.doFinal(message);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256을 쓸 수 없다.", e);
        }
    }
}
