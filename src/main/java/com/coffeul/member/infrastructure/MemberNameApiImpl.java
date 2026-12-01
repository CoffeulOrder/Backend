package com.coffeul.member.infrastructure;

import com.coffeul.member.api.MemberNameApi;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class MemberNameApiImpl implements MemberNameApi {

    private final NamedParameterJdbcTemplate jdbc;

    public MemberNameApiImpl(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<Long, String> findNamesByIds(Collection<Long> memberIds) {
        if (memberIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new LinkedHashMap<>();
        jdbc.query("SELECT id, COALESCE(nickname, name) AS display_name FROM member WHERE id IN (:memberIds)",
                Map.of("memberIds", memberIds),
                rs -> {
                    String displayName = rs.getString("display_name");
                    if (displayName != null) {
                        names.put(rs.getLong("id"), displayName);
                    }
                });
        return Map.copyOf(names);
    }
}
