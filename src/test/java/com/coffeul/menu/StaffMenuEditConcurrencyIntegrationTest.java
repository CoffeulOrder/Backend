package com.coffeul.menu;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * B-2: 메뉴 편집과 다른 요청이 겹칠 때의 결과. 겹침 순서를 우연에 맡기지 않으려고 별도 JDBC 연결이
 * 락을 쥔 채로 편집 요청을 보내고, 편집이 락 앞에서 기다리는 동안 다른 요청이 커밋한 것처럼 만든다.
 * MockMvc 요청은 다른 스레드의 트랜잭션이라 이 연결의 미커밋 변경은 일반 읽기에 보이지 않는다.
 */
class StaffMenuEditConcurrencyIntegrationTest extends AbstractStaffMenuEditTest {

    /** 편집이 락 앞에서 기다린다고 보기까지 기다리는 시간. 끝까지 처리되면 기다리지 않은 것이다. */
    private static final long BLOCKED_MILLIS = 1500;

    @Autowired private DataSource dataSource;

    /** 이 시간 안에 끝난 요청의 응답 코드. 아직 기다리는 중이면 null. */
    private static Integer finishedWithin(Future<Integer> request) throws Exception {
        try {
            return request.get(BLOCKED_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException stillWaiting) {
            return null;
        }
    }

    private static void execute(Connection connection, String sql, Object... args) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            statement.execute();
        }
    }

    private static long insert(Connection connection, String sql, Object... args) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private Future<Integer> putInBackground(ExecutorService pool, long menuId, Object body) {
        return pool.submit(() -> send(HttpMethod.PUT, MENUS + "/{menuId}", owner, PROOF, body, storeId, menuId)
                .andReturn().getResponse().getStatus());
    }

    @Test
    void anEditWaitingBehindAStoreReopenIsRefusedOnceTheStoreIsOpen() throws Exception {
        long menuId = createMenu("재오픈 경합", 3000);
        try (ExecutorService pool = Executors.newSingleThreadExecutor(); Connection reopen = dataSource.getConnection()) {
            reopen.setAutoCommit(false);
            // 점주가 매장을 열었지만 아직 커밋 전이라, 편집 요청의 일반 읽기는 CLOSED를 본다.
            execute(reopen, "UPDATE store SET status='OPEN' WHERE id=?", storeId);

            Future<Integer> edit = putInBackground(pool, menuId,
                    obj("name", "재오픈 후 이름", "price", 4000, "visible", true));
            Integer early = finishedWithin(edit);
            reopen.commit();

            int result = early != null ? early : edit.get(15, TimeUnit.SECONDS);
            assertThat(result).as("재오픈이 커밋된 뒤의 편집").isEqualTo(409);
        }
        assertThat(jdbc.queryForObject("SELECT name FROM menu_item WHERE id=?", String.class, menuId))
                .isEqualTo("재오픈 경합");
        assertThat(jdbc.queryForObject("SELECT status FROM store WHERE id=?", String.class, storeId)).isEqualTo("OPEN");
    }

    @Test
    void anInFlightEditHoldsTheStoreSoAReopenHasToWaitForIt() throws Exception {
        long menuId = createMenu("편집 중 재오픈", 3000);
        try (ExecutorService pool = Executors.newSingleThreadExecutor();
             Connection holder = dataSource.getConnection(); Connection reopen = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            execute(holder, "SELECT id FROM menu_item WHERE id=? FOR UPDATE", menuId);

            Future<Integer> edit = putInBackground(pool, menuId, obj("name", "편집 중 재오픈", "price", 4000, "visible", true));
            assertThat(finishedWithin(edit)).as("메뉴 락을 기다리는 편집").isNull();

            execute(reopen, "SET SESSION innodb_lock_wait_timeout=1");
            assertThatThrownBy(() -> execute(reopen, "UPDATE store SET status='OPEN' WHERE id=?", storeId))
                    .as("편집이 끝나기 전의 재오픈").hasMessageContaining("Lock wait timeout");

            holder.commit();
            assertThat(edit.get(15, TimeUnit.SECONDS)).isEqualTo(200);
        }
        assertThat(jdbc.queryForObject("SELECT status FROM store WHERE id=?", String.class, storeId)).isEqualTo("CLOSED");
    }

    @Test
    void aPutWaitingOnTheMenuLockSeesGroupsAnotherRequestAddedMeanwhile() throws Exception {
        long menuId = createMenu("옵션 경합", 3000);
        long groupId;
        long optionId;
        try (ExecutorService pool = Executors.newSingleThreadExecutor(); Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            execute(other, "SELECT id FROM menu_item WHERE id=? FOR UPDATE", menuId);

            // 편집은 권한 확인을 위해 이미 일반 읽기를 했고, 메뉴 락 앞에서 기다린다.
            Future<Integer> edit = putInBackground(pool, menuId,
                    obj("name", "옵션 경합", "price", 3000, "visible", true, "optionGroups", List.of()));
            assertThat(finishedWithin(edit)).as("메뉴 락을 기다리는 편집").isNull();

            // 락을 쥔 다른 요청이 그룹을 붙이고 커밋한다.
            groupId = insert(other, "INSERT INTO option_group (menu_item_id, name, option_type, is_required, "
                    + "min_select, max_select) VALUES (?, '늦게 붙은 그룹', 'EXTRA', FALSE, 0, 1)", menuId);
            optionId = insert(other, "INSERT INTO option_item (option_group_id, name, price_delta, is_default) "
                    + "VALUES (?, '늦게 붙은 옵션', 0, FALSE)", groupId);
            other.commit();

            assertThat(edit.get(15, TimeUnit.SECONDS)).isEqualTo(200);
        }
        // optionGroups: [] 는 "옵션 그룹 없음"이어야 하므로 커밋된 그룹도 걷어낸다.
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM option_group WHERE id=?", Boolean.class,
                groupId)).as("늦게 붙은 그룹 제거 표시").isTrue();
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM option_item WHERE id=?", Boolean.class,
                optionId)).as("늦게 붙은 옵션 제거 표시").isTrue();
        send(HttpMethod.GET, MENUS, owner, null, null, storeId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].optionGroups.length()").value(0));
    }
}
