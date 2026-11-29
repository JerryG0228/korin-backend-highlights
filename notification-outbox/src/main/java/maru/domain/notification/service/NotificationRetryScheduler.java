package maru.domain.notification.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import maru.domain.notification.Notification;
import maru.domain.notification.repository.NotificationRepository;
import maru.global.push.service.interfaces.PushNotifier;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 발송 도중 유실된 알림을 다시 내보낸다.
 *
 * <p>알림 행은 메시지 저장과 같은 트랜잭션에서 만들어지고, 발송은 커밋 이후 비동기로 나간다.
 * 그 사이에 서버가 죽으면 행만 남고 아무 데도 나가지 않는다. 그 구간을 메우는 것이 이 워커다.
 * SQS 에 일단 들어간 뒤의 실패는 SQS redrive 가 맡으므로 여기서 볼 일이 아니다.
 *
 * <p>중복 발송은 {@code PushQueueConsumer} 의 {@code checkIsSent} 가 막는다.
 *
 * <p>마감({@code expires_at})이 있는 행은 5분이 아니라 마감까지 다시 보낸다(API 11.4). 마감이 지난 행은 어느 경로로도 보내지 않는다.
 *
 * <p>ponytail: 서버 1대를 전제로 잠금 없이 돈다. 인스턴스가 늘면 같은 행을 여러 대가 집어
 * 중복 발행한다(FCM 중복 발송은 checkIsSent 가 막지만 SQS 낭비는 남는다). 늘릴 때 행 잠금이나
 * 리더 선출이 필요하다. WebSocket SimpleBroker 도 1대 전용이라 어차피 같이 다뤄야 한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationRetryScheduler {

    /** 이보다 최근에 만들어진 것은 정상 경로가 보내는 중일 수 있어 건드리지 않는다. */
    private static final Duration SETTLE = Duration.ofSeconds(60);

    /**
     * 이보다 오래된 것은 포기한다. 재시도 횟수 컬럼을 따로 두지 않고 나이로 자른다 —
     * 컬럼을 늘리지 않아도 상한이 생기고, 재시도마다 UPDATE 를 쓰지 않아도 된다.
     * 유실 구간은 커밋과 발송 사이의 몇 초라, 5분이면 충분히 넉넉하다.
     */
    private static final Duration GIVE_UP_AFTER = Duration.ofMinutes(5);

    /** 마감이 있는 행(리마인더)을 찾는 창. 리마인더 마감은 만든 뒤 24시간 안이다. */
    private static final Duration EXPIRY_WINDOW = Duration.ofHours(25);

    /** 한 번에 읽어 올 상한. 쌓였을 때 한 번에 다 읽지 않는다. */
    private static final int BATCH_LIMIT = 200;

    private final NotificationRepository notificationRepository;
    private final PushNotifier pushNotifier;

    @Scheduled(fixedDelay = 60_000)
    public void resendUnsent() {
        Instant now = Instant.now();
        List<Notification> unsent = new ArrayList<>(notificationRepository.findUnsent(
                now.minus(SETTLE), now.minus(GIVE_UP_AFTER), PageRequest.of(0, BATCH_LIMIT)));
        unsent.addAll(notificationRepository.findUnsentUntilExpiry(
                now, now.minus(SETTLE), now.minus(EXPIRY_WINDOW), PageRequest.of(0, BATCH_LIMIT)));

        if (unsent.isEmpty()) {
            return;
        }

        log.warn("[NOTIF-RETRY] 미발송 알림 재발행 - count={}", unsent.size());
        try {
            pushNotifier.publishAll(unsent);
        } catch (Exception e) {
            log.error("[NOTIF-RETRY] 재발행 실패 - count={}", unsent.size(), e);
        }
    }
}
