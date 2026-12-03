package com.coffeul.store;

import com.coffeul.store.api.StorePinVerificationPort.Scope;
import com.coffeul.store.application.StorePinProofCodec;
import com.coffeul.store.application.StorePinProofCodec.Proof;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class StorePinProofCodecTest {

    private static final String SECRET = "test-secret-test-secret-test-secret-0123456789";
    private final StorePinProofCodec codec = new StorePinProofCodec(SECRET);
    private final Proof proof = new Proof(7L, 11L, Scope.SALES, 3, Instant.ofEpochSecond(1_800_000_000L));

    @Test
    void 만든_증명을_그대로_읽는다() {
        assertThat(codec.decode(codec.encode(proof))).contains(proof);
    }

    @Test
    void 내용을_바꾼_증명은_읽지_않는다() {
        String token = codec.encode(proof);
        String signature = token.substring(token.indexOf('.'));
        String forgedBody = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("p1|7|11|MENU_WRITE|3|1800000000".getBytes());
        assertThat(codec.decode(forgedBody + signature)).isEmpty();
    }

    @Test
    void 다른_키로_만든_증명은_읽지_않는다() {
        String other = new StorePinProofCodec(SECRET + "x").encode(proof);
        assertThat(codec.decode(other)).isEmpty();
    }

    @Test
    void 형식이_틀린_값은_읽지_않는다() {
        assertThat(codec.decode(null)).isEmpty();
        assertThat(codec.decode("")).isEmpty();
        assertThat(codec.decode("abc")).isEmpty();
        assertThat(codec.decode("a.b.c")).isEmpty();
        assertThat(codec.decode("!!!.???")).isEmpty();
        assertThat(codec.decode("a".repeat(400))).isEmpty();
    }

    @Test
    void 증명에_PIN이나_키가_들어가지_않는다() {
        String body = new String(Base64.getUrlDecoder().decode(codec.encode(proof).split("\\.")[0]));
        assertThat(body).isEqualTo("p1|7|11|SALES|3|1800000000");
    }
}
