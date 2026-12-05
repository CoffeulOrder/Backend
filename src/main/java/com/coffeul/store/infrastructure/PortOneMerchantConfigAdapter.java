package com.coffeul.store.infrastructure;

import com.coffeul.payment.api.PaymentAttemptView;
import com.coffeul.payment.api.PortOneMerchantConfigPort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
public class PortOneMerchantConfigAdapter implements PortOneMerchantConfigPort {
    private final JdbcTemplate jdbc;
    private final String reviewChannelKey;
    private final boolean reviewEnabled;

    public PortOneMerchantConfigAdapter(JdbcTemplate jdbc,
            @Value("${coffeul.app-review.portone-channel-key:}") String reviewChannelKey,
            @Value("${coffeul.app-review.enabled:false}") boolean reviewEnabled) {
        this.jdbc = jdbc;
        this.reviewChannelKey = reviewChannelKey;
        this.reviewEnabled = reviewEnabled;
    }

    /** 심사용 매장은 PG 값이 없는 내부 설정(APP_REVIEW)만, 일반 매장은 INICIS_V2 설정만 사용한다. */
    @Override
    public Optional<Config> findActiveConfig(Long storeId) {
        return jdbc.query("""
                SELECT pg.id, pg.portone_store_id, pg.client_key, s.app_review FROM merchant_pg pg
                JOIN store s ON s.merchant_id = pg.merchant_id
                WHERE s.id = ? AND pg.status = 'ACTIVE'
                    AND pg.pg_provider = IF(s.app_review, ?, 'INICIS_V2')
                """, (rs, row) -> {
            boolean appReview = rs.getBoolean("app_review");
            return new Config(rs.getLong("id"), appReview ? null : rs.getString("portone_store_id"),
                    appReview ? null : rs.getString("client_key"), appReview);
        }, storeId, PaymentAttemptView.APP_REVIEW_PROVIDER).stream().filter(this::usable).findFirst();
    }

    private boolean usable(Config config) {
        if (config.appReview()) return reviewEnabled;
        // 일반 매장에 심사용 TEST 채널이 연결되면 실청구 없이 주문되므로 계속 차단한다.
        return reviewChannelKey.isBlank() || !reviewChannelKey.equals(config.channelKey());
    }
}
