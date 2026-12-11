package com.coffeul.notification.infrastructure;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class FcmDeviceRepository {
    private final JdbcTemplate jdbc;

    public FcmDeviceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void register(long memberId, String familyId, String token) {
        jdbc.update("""
                INSERT INTO fcm_device (member_id, session_family_id, token, registered_at)
                VALUES (?, ?, ?, UTC_TIMESTAMP(6)) AS incoming
                ON DUPLICATE KEY UPDATE member_id = incoming.member_id, session_family_id = incoming.session_family_id,
                    registered_at = incoming.registered_at, active = TRUE
                """, memberId, familyId, token);
    }

    public void deactivateFamily(long memberId, String familyId) {
        jdbc.update("UPDATE fcm_device SET active = FALSE WHERE member_id = ? AND session_family_id = ? AND active = TRUE",
                memberId, familyId);
    }

    public void deactivateAll(long memberId) {
        jdbc.update("UPDATE fcm_device SET active = FALSE WHERE member_id = ? AND active = TRUE", memberId);
    }
}
