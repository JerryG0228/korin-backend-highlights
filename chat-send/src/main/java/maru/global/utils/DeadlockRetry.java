package maru.global.utils;

import lombok.extern.slf4j.Slf4j;

import java.sql.SQLException;

/**
 * 교착에서 진 트랜잭션을 처음부터 다시 돌린다. InnoDB 는 교착을 찾으면 한쪽을 롤백한다(MySQL 1213, SQLState 40001).
 * 그 밖의 잠금 오류(대기 초과 1205, 잠금 표 용량 초과 1206)는 다시 돌리지 않는다.
 * <p>
 * 반드시 {@code @Transactional} 바깥(컨트롤러)에서 부른다. 안에서 부르면 같은 트랜잭션이 이미 롤백 전용이라 다시 돌려도 소용없다.
 * 시도마다 새 트랜잭션이라 상태를 처음부터 다시 읽는다. 요청 내내 열린 영속성 컨텍스트(OSIV)도 롤백 때 비워진다(JpaTransactionManager).
 * 되돌릴 수 없는 부수효과(푸시·WS·S3·Redis 세션 폐기)는 커밋 뒤에만 나가는 경로에만 쓴다.
 */
@Slf4j
public final class DeadlockRetry {

    static final int MAX_ATTEMPTS = 3;
    private static final int MYSQL_DEADLOCK = 1213;

    private DeadlockRetry() {
    }

    public static void run(Runnable work) {
        for (int attempt = 1; ; attempt++) {
            try {
                work.run();
                return;
            } catch (RuntimeException e) {
                if (attempt >= MAX_ATTEMPTS || !isDeadlockLoser(e)) {
                    throw e;
                }
                log.warn("교착으로 롤백돼 다시 시도한다. attempt={}", attempt, e);
            }
        }
    }

    /**
     * 원인 사슬의 SQLException 으로만 판단한다. MySQL 교착은 1213(SQLState 40001), H2 는 SQLState 40001 이다.
     * Spring 예외 종류로는 판단하지 않는다. CannotAcquireLockException 은 잠금 대기 초과(1205)·잠금 표 용량 초과(1206)도 담아,
     * 그런 오류까지 바로 두 번 더 돌리게 된다.
     */
    static boolean isDeadlockLoser(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && (sql.getErrorCode() == MYSQL_DEADLOCK || "40001".equals(sql.getSQLState()))) {
                return true;
            }
        }
        return false;
    }
}
