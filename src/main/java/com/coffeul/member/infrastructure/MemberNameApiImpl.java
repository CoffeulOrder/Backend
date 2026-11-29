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
        jdbc.query("SELECT id, name FROM member WHERE id IN (:memberIds)", Map.of("memberIds", memberIds),
                rs -> {
                    names.put(rs.getLong("id"), rs.getString("name"));
                });
        return Map.copyOf(names);
    }
}
