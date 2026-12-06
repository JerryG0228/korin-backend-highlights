package maru.global.ws.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import maru.domain.chat.dto.converter.ChatMessageConverter;
import maru.domain.chat.dto.response.ChatMessageRes;
import maru.domain.chat.repository.ChatMessageRepository;
import maru.domain.notification.service.NotificationService;
import maru.domain.notification.service.QuoteTranslator;
import maru.global.config.ChatFanoutExecutorConfig;
import maru.global.i18n.AppLanguage;
import maru.global.ws.event.ChatFanoutEvent;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * 메시지 저장이 커밋된 뒤에 브로드캐스트와 알림 발송을 한다.
 *
 * <p>예전에는 이 일이 메시지 저장과 같은 트랜잭션 안에 있었다. 수신자 275명이면 약 7초가 걸리는데,
 * 그동안 DB 락과 커넥션과 STOMP 인바운드 스레드를 전부 붙잡고 있었다. 커넥션 풀은 10개,
 * 인바운드 스레드는 4개뿐이라 큰 방 전송 몇 건이 겹치면 무관한 방의 메시지까지 밀렸다.
 *
 * <p>커밋 이후로 옮기면서 부수 효과도 하나 사라졌다. 예전에는 브로드캐스트가 커밋 전에 나가서,
 * 뒤에서 롤백되면 화면에는 떴는데 DB 에는 없는 메시지가 남았다.
 */
@Slf4j
@Component
public class ChatFanoutListener {

    private final RoomFrameSender roomFrameSender;
    private final NotificationService notificationService;
    private final MeterRegistry meterRegistry;
    private final QuoteTranslator quoteTranslator;
    private final ChatMessageRepository chatMessageRepository;
    private final Executor executor;

    public ChatFanoutListener(
            RoomFrameSender roomFrameSender,
            NotificationService notificationService,
            MeterRegistry meterRegistry,
            QuoteTranslator quoteTranslator,
            ChatMessageRepository chatMessageRepository,
            @Qualifier(ChatFanoutExecutorConfig.CHAT_FANOUT_EXECUTOR) Executor executor
    ) {
        this.roomFrameSender = roomFrameSender;
        this.notificationService = notificationService;
        this.meterRegistry = meterRegistry;
        this.quoteTranslator = quoteTranslator;
        this.chatMessageRepository = chatMessageRepository;
        this.executor = executor;
    }

    /**
     * 방에 브로드캐스트한다. 커밋 직후 같은 스레드에서 바로 한다.
     * <p>
     * 알림 발송과 한 작업으로 묶으면 안 된다. 발송은 전용 스레드풀에서 도는데, 큰 방 전송이
     * 풀을 채우고 있으면 뒤에 들어온 작업이 큐에서 기다린다. 브로드캐스트가 그 작업 안에 있으면
     * 무관한 방의 메시지가 화면에 늦게 뜬다 — dev 측정에서 카나리아 왕복 p95 가 1.8초까지
     * 늘어났다. 브로드캐스트 자체는 인메모리 브로커로 보내는 것이라 사실상 공짜다.
     */
    @Order(0)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void broadcast(ChatFanoutEvent event) {
        try {
            roomFrameSender.send(
                    WsChatService.CHAT_ROOM_TOPIC + event.roomId(), currentShape(event.response()), event.onlyMemberId()
            );
            log.info("메시지 브로드캐스트 완료 - messageId: {}", event.response().getId());
        } catch (Exception e) {
            log.error("메시지 브로드캐스트 실패 - roomId: {}", event.roomId(), e);
        }
    }

    /**
     * 수신자별 알림을 발송한다. 수신자 수에 비례해 길어지는 구간이라 전용 스레드풀에서 돈다.
     * 일반 텍스트 메시지는 받는 사람 언어마다 한 번 번역(최대 3초)한 뒤 그 언어 행의 본문을 바꿔 보낸다.
     * 번역을 기다리는 동안은 이 풀의 스레드를 놓는다. 붙잡으면 4개뿐인 스레드가 무관한 방의 발송까지 막는다.
     */
    @Order(1)
    @Async(ChatFanoutExecutorConfig.CHAT_FANOUT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleChatFanout(ChatFanoutEvent event) {
        long startNanos = System.nanoTime();
        if (changedSinceSaved(event)) {
            return;
        }
        if (event.quote() == null) {
            deliver(event, Map.of(), startNanos);
            return;
        }
        try {
            quoteTranslator.translate(event.quote(), event.notificationIds().keySet())
                    .thenAcceptAsync(quotes -> deliver(event, translatedBodies(event, quotes), startNanos), executor)
                    .exceptionally(e -> {
                        log.error("채팅 fan-out 실패 - roomId: {}", event.roomId(), e);
                        return null;
                    });
        } catch (Exception e) {
            log.error("채팅 fan-out 실패 - roomId: {}", event.roomId(), e);
        }
    }

    /**
     * 커밋과 이 브로드캐스트 사이에 모두에게서 삭제됐으면 원문 대신 가린 모양을 보낸다. 답장이 인용한 원문이 그사이 지워졌으면 인용을 가린다(API 7.3).
     * 커밋 직후 같은 스레드라 메시지를 저장한 영속성 컨텍스트가 아직 남아 있다. 그래서 엔티티가 아니라 revokedAt 값만 다시 읽는다.
     */
    private ChatMessageRes currentShape(ChatMessageRes response) {
        Optional<Instant> revokedAt = chatMessageRepository.findRevokedAtById(response.getId());
        if (revokedAt.isPresent()) {
            return ChatMessageConverter.revoked(response, revokedAt.get());
        }
        ChatMessageRes.ReplyToSummary replyTo = response.getReplyTo();
        if (replyTo != null && !replyTo.isUnavailable() && chatMessageRepository.findRevokedAtById(replyTo.getId()).isPresent()) {
            return ChatMessageConverter.withUnavailableReplyTo(response);
        }
        return response;
    }

    /**
     * 커밋 뒤 번역·발송 전에 메시지가 지워졌거나 다시 고쳐졌으면 아무것도 하지 않는다(API 7.12).
     * 지운 원문을 번역 API 로 보내지 않으려는 것이다. 그 사이의 안 나간 푸시는 수정·삭제 트랜잭션이 이미 닫았다.
     */
    private boolean changedSinceSaved(ChatFanoutEvent event) {
        return chatMessageRepository.findById(event.response().getId())
                .map(message -> message.isRevoked()
                        || !Objects.equals(message.getEditedAt(), event.response().getEditedAt()))
                .orElse(false);
    }

    private void deliver(ChatFanoutEvent event, Map<Long, String> bodies, long startNanos) {
        try {
            // 행은 이미 메시지와 같은 트랜잭션에서 저장됐다. 여기서는 발송만 한다.
            // 10건 단위로 묶어 발행하고, 개별 실패는 안에서 로그로 처리해 나머지를 막지 않는다.
            notificationService.deliverSaved(event.allNotificationIds(), bodies);
        } catch (Exception e) {
            log.error("채팅 fan-out 실패 - roomId: {}", event.roomId(), e);
        } finally {
            Timer.builder("chat.fanout")
                    .tag("receivers", receiverBucket(event.receiverCount()))
                    .publishPercentiles(0.5, 0.95, 0.99)
                    .register(meterRegistry)
                    .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
        }
    }

    /** 원문과 다르게 옮겨진 언어의 행만 본문을 바꾼다. 일반 메시지는 본문이 곧 메시지 글이다. */
    private static Map<Long, String> translatedBodies(ChatFanoutEvent event, Map<AppLanguage, String> quotes) {
        Map<Long, String> bodies = new HashMap<>();
        event.notificationIds().forEach((language, ids) -> {
            String text = quotes.get(language);
            if (text != null && !text.equals(event.quote().text())) {
                ids.forEach(id -> bodies.put(id, text));
            }
        });
        return bodies;
    }

    // 수신자 수를 구간으로 묶는다. 방마다 태그를 만들면 시계열이 무한히 늘어난다.
    private static String receiverBucket(int count) {
        if (count <= 10) return "0-10";
        if (count <= 50) return "11-50";
        if (count <= 100) return "51-100";
        if (count <= 300) return "101-300";
        return "300+";
    }
}
