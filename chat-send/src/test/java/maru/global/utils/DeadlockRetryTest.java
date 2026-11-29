package maru.global.utils;

import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DeadlockLoserDataAccessException;

import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeadlockRetryTest {

    @Test
    void 교착에서_지면_다시_돌려_성공한다() {
        AtomicInteger calls = new AtomicInteger();

        DeadlockRetry.run(() -> {
            if (calls.incrementAndGet() == 1) {
                throw new CannotAcquireLockException("deadlock", deadlock());
            }
        });

        assertThat(calls).hasValue(2);
    }

    @Test
    void 세_번까지만_돌리고_마지막_예외를_올린다() {
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> DeadlockRetry.run(() -> {
            calls.incrementAndGet();
            throw new DeadlockLoserDataAccessException("deadlock", deadlock());
        })).isInstanceOf(DeadlockLoserDataAccessException.class);

        assertThat(calls).hasValue(DeadlockRetry.MAX_ATTEMPTS);
    }

    @Test
    void 번역되지_않은_JPA_예외도_SQLState_40001_이면_교착이다() {
        RuntimeException jpa = new jakarta.persistence.PessimisticLockException(
                new RuntimeException(new SQLException("Deadlock found", "40001", 1213)));

        assertThat(DeadlockRetry.isDeadlockLoser(jpa)).isTrue();
    }

    /** Hibernate 는 1206(잠금 표 용량 초과)도 LockAcquisitionException 으로, Spring 은 그것을 CannotAcquireLockException 으로 바꾼다. */
    @Test
    void 교착이_아닌_잠금_오류는_한_번만_돌린다() {
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> DeadlockRetry.run(() -> {
            calls.incrementAndGet();
            throw new CannotAcquireLockException("lock table full",
                    new RuntimeException(new SQLException("The total number of locks exceeds the lock table size", "HY000", 1206)));
        })).isInstanceOf(CannotAcquireLockException.class);

        assertThat(calls).hasValue(1);
    }

    @Test
    void 교착이_아닌_예외는_다시_돌리지_않는다() {
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> DeadlockRetry.run(() -> {
            calls.incrementAndGet();
            throw new DataIntegrityViolationException("dup");
        })).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(calls).hasValue(1);
    }

    /** Hibernate·Spring 이 감싸는 모양 그대로: 번역 예외 → JDBC 예외 → MySQL 1213 */
    private static RuntimeException deadlock() {
        return new RuntimeException(new SQLException("Deadlock found when trying to get lock; try restarting transaction", "40001", 1213));
    }
}
