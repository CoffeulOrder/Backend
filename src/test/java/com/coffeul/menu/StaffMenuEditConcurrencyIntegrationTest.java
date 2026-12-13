package com.coffeul.menu;

import com.coffeul.store.api.StoreQueryApi;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * B-2: 메뉴 편집과 다른 요청이 겹칠 때의 결과. 겹침 순서를 우연에 맡기지 않으려고 별도 JDBC 연결이
 * 락을 쥔 채로 편집 요청을 보내고, 편집이 락 앞에서 기다리는 동안 다른 요청이 커밋한 것처럼 만든다.
 * MockMvc 요청은 다른 스레드의 트랜잭션이라 이 연결의 미커밋 변경은 일반 읽기에 보이지 않는다.
 *
 * <p>순서는 시간이 아니라 신호로 맞춘다. 편집은 권한·매장을 일반 읽기로 확인(= 읽기 스냅샷 생성)한 직후 PIN 증명을
 * 검증하므로, 목으로 바꾼 증명 검증이 불린 순간을 "편집이 스냅샷을 만들었다"는 신호로 쓴다. 그 신호 뒤에 다른 요청을
 * 커밋하면, 편집이 잠금 읽기를 하지 않는 구현은 낡은 값을 그대로 쓰게 된다.
 *
 * <p>별도 연결은 풀이 아니라 직접 연 연결이다. 락 대기 시간(innodb_lock_wait_timeout) 같은 세션 설정을 바꿔도
 * 닫으면 세션째 사라져서, 풀로 돌아가 다른 통합 테스트에 남을 일이 없다.
 */
class StaffMenuEditConcurrencyIntegrationTest extends AbstractStaffMenuEditTest {

    private static final long WAIT_SECONDS = 30;
    private static final long LOCK_WAIT_PROBE_MILLIS = 15_000;

    @Autowired private StoreQueryApi storeQuery;
    @Autowired private PlatformTransactionManager transactions;

    private static Connection rawConnection() throws SQLException {
        return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
    }

    /** 편집이 권한·매장 읽기를 마치고 PIN 증명을 검증하는 순간 풀리는 신호. */
    private CountDownLatch signalWhenAccessChecksPass() {
        CountDownLatch passed = new CountDownLatch(1);
        doAnswer(invocation -> {
            passed.countDown();
            return null;
        }).when(pin).requireProof(any(), any(), any(), any());
        return passed;
    }

    private static void awaitSignal(CountDownLatch signal) throws InterruptedException {
        assertThat(signal.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("편집 요청이 권한 확인을 마침").isTrue();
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

    /**
     * 매장 행에 쓰기 잠금을 걸 수 없는지(= 누가 그 행을 공유 잠금으로 쥐고 있는지)를 본다.
     * 프로브 연결의 락 대기 시간은 1초라, 막히면 1초 뒤 예외로 알려 준다. 막히지 않으면 바로 잠갔다 풀기 때문에
     * 상태를 바꾸지 않는다(자동 커밋).
     */
    private static boolean storeIsLockedAgainstWriters(Connection probe, long storeId) throws SQLException {
        try {
            execute(probe, "SELECT id FROM store WHERE id=? FOR UPDATE", storeId);
            return false;
        } catch (SQLException ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("Lock wait timeout")) {
                return true;
            }
            throw ex;
        }
    }

    private Future<Integer> putInBackground(ExecutorService pool, long menuId, Object body) {
        return pool.submit(() -> send(HttpMethod.PUT, MENUS + "/{menuId}", owner, PROOF, body, storeId, menuId)
                .andReturn().getResponse().getStatus());
    }

    @Test
    void anEditWaitingBehindAStoreReopenIsRefusedOnceTheStoreIsOpen() throws Exception {
        long menuId = createMenu("재오픈 경합", 3000);
        CountDownLatch snapshotTaken = signalWhenAccessChecksPass();
        try (ExecutorService pool = Executors.newSingleThreadExecutor(); Connection reopen = rawConnection()) {
            reopen.setAutoCommit(false);
            // 점주가 매장을 열었지만 아직 커밋 전이라, 편집 요청의 일반 읽기는 CLOSED를 본다.
            execute(reopen, "UPDATE store SET status='OPEN' WHERE id=?", storeId);

            Future<Integer> edit = putInBackground(pool, menuId,
                    obj("name", "재오픈 후 이름", "price", 4000, "visible", true));
            // 편집이 CLOSED를 읽은 뒤에야 재오픈을 커밋한다. 편집이 상태를 다시 잠금 읽기로 확인하지 않으면 여기서 200이 된다.
            awaitSignal(snapshotTaken);
            reopen.commit();

            assertThat(edit.get(WAIT_SECONDS, TimeUnit.SECONDS)).as("재오픈이 커밋된 뒤의 편집").isEqualTo(409);
        }
        assertThat(jdbc.queryForObject("SELECT name FROM menu_item WHERE id=?", String.class, menuId))
                .isEqualTo("재오픈 경합");
        assertThat(jdbc.queryForObject("SELECT status FROM store WHERE id=?", String.class, storeId)).isEqualTo("OPEN");
    }

    @Test
    void anInFlightEditHoldsTheStoreSoAReopenHasToWaitForIt() throws Exception {
        long menuId = createMenu("편집 중 재오픈", 3000);
        try (ExecutorService pool = Executors.newSingleThreadExecutor();
             Connection holder = rawConnection(); Connection probe = rawConnection()) {
            holder.setAutoCommit(false);
            execute(holder, "SELECT id FROM menu_item WHERE id=? FOR UPDATE", menuId);
            execute(probe, "SET SESSION innodb_lock_wait_timeout=1");
            assertThat(storeIsLockedAgainstWriters(probe, storeId)).as("편집 전에는 매장 행이 잠겨 있지 않음").isFalse();

            Future<Integer> edit = putInBackground(pool, menuId, obj("name", "편집 중 재오픈", "price", 4000, "visible", true));

            // 편집이 영업 상태를 공유 잠금으로 읽을 때까지(= 쓰기 잠금이 막힐 때까지) 기다린다. 편집은 메뉴 락 앞에서 멈춰 있다.
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(LOCK_WAIT_PROBE_MILLIS);
            boolean locked = storeIsLockedAgainstWriters(probe, storeId);
            while (!locked && !edit.isDone() && System.nanoTime() < deadline) {
                Thread.sleep(100);
                locked = storeIsLockedAgainstWriters(probe, storeId);
            }
            assertThat(edit.isDone()).as("메뉴 락을 기다리는 편집").isFalse();
            assertThat(locked).as("편집이 끝나기 전의 재오픈(매장 행 쓰기 잠금)은 기다려야 함").isTrue();

            holder.commit();
            assertThat(edit.get(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(storeIsLockedAgainstWriters(probe, storeId)).as("편집이 커밋되면 잠금이 풀림").isFalse();
        }
        assertThat(jdbc.queryForObject("SELECT status FROM store WHERE id=?", String.class, storeId)).isEqualTo("CLOSED");
    }

    @Test
    void aPutWaitingOnTheMenuLockSeesGroupsAnotherRequestAddedMeanwhile() throws Exception {
        long menuId = createMenu("옵션 경합", 3000);
        CountDownLatch snapshotTaken = signalWhenAccessChecksPass();
        long groupId;
        long optionId;
        try (ExecutorService pool = Executors.newSingleThreadExecutor(); Connection other = rawConnection()) {
            other.setAutoCommit(false);
            execute(other, "SELECT id FROM menu_item WHERE id=? FOR UPDATE", menuId);

            Future<Integer> edit = putInBackground(pool, menuId,
                    obj("name", "옵션 경합", "price", 3000, "visible", true, "optionGroups", List.of()));
            // 편집이 일반 읽기로 읽기 스냅샷을 만든 뒤에, 메뉴 락을 쥔 다른 요청이 그룹을 붙이고 커밋한다.
            awaitSignal(snapshotTaken);
            groupId = insert(other, "INSERT INTO option_group (menu_item_id, name, option_type, is_required, "
                    + "min_select, max_select) VALUES (?, '늦게 붙은 그룹', 'EXTRA', FALSE, 0, 1)", menuId);
            optionId = insert(other, "INSERT INTO option_item (option_group_id, name, price_delta, is_default) "
                    + "VALUES (?, '늦게 붙은 옵션', 0, FALSE)", groupId);
            other.commit();

            assertThat(edit.get(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(200);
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

    @Test
    void theStoreStatusLockReadNeedsATransactionSoTheLockCannotBeReleasedAtOnce() {
        // 트랜잭션 밖의 FOR SHARE는 문장이 끝나자마자 잠금이 풀려 아무것도 막지 못한다. 그런 호출은 거절한다.
        assertThatThrownBy(() -> storeQuery.findStatusForShare(storeId))
                .isInstanceOf(IllegalTransactionStateException.class);

        Optional<String> inside = new TransactionTemplate(transactions).execute(txStatus -> storeQuery.findStatusForShare(storeId));
        assertThat(inside).contains("CLOSED");
    }
}
