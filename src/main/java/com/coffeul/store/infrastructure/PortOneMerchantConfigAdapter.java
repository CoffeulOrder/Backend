package com.coffeul.store.infrastructure;

import com.coffeul.payment.api.PortOneMerchantConfigPort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
public class PortOneMerchantConfigAdapter implements PortOneMerchantConfigPort {
    private final JdbcTemplate jdbc;
    private final String reviewStoreId;
    private final String reviewChannelKey;
    private final boolean reviewEnabled;

    public PortOneMerchantConfigAdapter(JdbcTemplate jdbc,
            @Value("${coffeul.app-review.portone-store-id:}") String reviewStoreId,
            @Value("${coffeul.app-review.portone-channel-key:}") String reviewChannelKey,
            @Value("${coffeul.app-review.enabled:false}") boolean reviewEnabled) {
        this.jdbc = jdbc;
        this.reviewStoreId = reviewStoreId;
        this.reviewChannelKey = reviewChannelKey;
        this.reviewEnabled = reviewEnabled;
    }

    @Override
    public Optional<Config> findActiveInicisConfig(Long storeId) {
        return jdbc.query("""
                SELECT pg.id, pg.portone_store_id, pg.client_key, s.app_review FROM merchant_pg pg
                JOIN store s ON s.merchant_id = pg.merchant_id
                WHERE s.id = ? AND pg.pg_provider = 'INICIS_V2' AND pg.status = 'ACTIVE'
                """, (rs, row) -> new Config(rs.getLong("id"), rs.getString("portone_store_id"),
                rs.getString("client_key"), rs.getBoolean("app_review")), storeId).stream()
                .filter(this::matchesPaymentMode).findFirst();
    }

    private boolean matchesPaymentMode(Config config) {
        boolean pinnedChannel = !reviewChannelKey.isBlank() && reviewChannelKey.equals(config.channelKey());
        if (!config.appReview()) return !pinnedChannel;
        return reviewEnabled && pinnedChannel && !reviewStoreId.isBlank() && reviewStoreId.equals(config.portOneStoreId());
    }
}
