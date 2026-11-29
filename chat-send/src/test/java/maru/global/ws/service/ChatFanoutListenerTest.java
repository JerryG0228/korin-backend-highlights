package maru.global.ws.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import maru.domain.chat.dto.response.ChatMessageRes;
import maru.domain.chat.entity.ChatMessage;
import maru.domain.notification.event.Quote;
import maru.domain.notification.service.NotificationService;
import maru.domain.notification.service.QuoteTranslator;
import maru.global.i18n.AppLanguage;
import maru.global.ws.event.ChatFanoutEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static maru.domain.chat.enums.MessageType.COMMON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class ChatFanoutListenerTest {

    @Mock private SimpMessagingTemplate messagingTemplate;
    @Mock private NotificationService notificationService;
    @Mock private QuoteTranslator quoteTranslator;
    @Mock private maru.domain.chat.repository.ChatMessageRepository chatMessageRepository;

    private SimpleMeterRegistry meterRegistry;
    private ChatFanoutListener listener;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        listener = new ChatFanoutListener(new RoomFrameSender(messagingTemplate, null, null), notificationService, meterRegistry, quoteTranslator,
                chatMessageRepository, Runnable::run);
    }

    @Test
    @DisplayName("브로드캐스트는 알림 발송과 분리돼 있다 — 발송 큐가 밀려도 화면에는 바로 뜬다")
    void broadcastIsSeparateFromDelivery() {
        ChatFanoutEvent event = event(11L, 12L);

        listener.broadcast(event);

        verify(messagingTemplate).convertAndSend(
                WsChatService.CHAT_ROOM_TOPIC + 94L, event.response());
        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("알림 발송은 저장된 id 만 넘기고 브로드캐스트를 다시 하지 않는다")
    void deliversWithoutRebroadcasting() {
        ChatFanoutEvent event = event(11L, 12L);

        listener.handleChatFanout(event);

        verify(notificationService).deliverSaved(List.of(11L, 12L), Map.of());
        verifyNoInteractions(quoteTranslator);
        verifyNoInteractions(messagingTemplate);
        assertThat(meterRegistry.find("chat.fanout").timer()).isNotNull();
    }

    @Test
    @DisplayName("알림 발송이 실패해도 fan-out 이 예외를 던지지 않는다 — 메시지는 이미 저장됐다")
    void deliveryFailureIsContained() {
        ChatFanoutEvent event = event(11L, 12L);
        willThrow(new RuntimeException("SQS down")).given(notificationService).deliverSaved(any(), any());

        listener.handleChatFanout(event);

        // 계측은 실패해도 남아야 개선 전후를 비교할 수 있다
        assertThat(meterRegistry.find("chat.fanout").timer()).isNotNull();
    }

    @Test
    @DisplayName("그룹 채팅 본문은 받는 사람 언어마다 한 번 번역해 그 언어 행의 본문만 바꾼다")
    void translatesOncePerLanguageAndRewritesThatLanguagesRows() {
        Map<AppLanguage, List<Long>> ids = new EnumMap<>(AppLanguage.class);
        ids.put(AppLanguage.EN, List.of(11L, 12L));
        ids.put(AppLanguage.KO, List.of(13L, 14L));
        ids.put(AppLanguage.ZH, List.of(15L));
        Quote quote = Quote.chatMessage(500L, "hello");
        ChatFanoutEvent event = new ChatFanoutEvent(94L, response(), 6, ids, List.of(16L), quote, null);
        Map<AppLanguage, String> translated = new EnumMap<>(AppLanguage.class);
        translated.put(AppLanguage.EN, "hello");
        translated.put(AppLanguage.KO, "안녕");
        translated.put(AppLanguage.ZH, "hello"); // 시간 초과 등으로 원문이 돌아온 언어는 그대로 둔다
        given(quoteTranslator.translate(quote, ids.keySet())).willReturn(CompletableFuture.completedFuture(translated));

        listener.handleChatFanout(event);

        verify(quoteTranslator, times(1)).translate(any(), any());
        // 16 은 언어가 없는 수신자라 번역 대상이 아니고 저장된 원문 본문 그대로 나간다
        verify(notificationService).deliverSaved(List.of(11L, 12L, 13L, 14L, 15L, 16L), Map.of(13L, "안녕", 14L, "안녕"));
        assertThat(meterRegistry.find("chat.fanout").timer()).isNotNull();
    }

    @Test
    @DisplayName("커밋 뒤 메시지가 지워졌거나 다시 고쳐졌으면 번역도 발송도 하지 않는다")
    void skipsRevokedOrReEditedMessage() {
        Quote quote = Quote.chatMessage(500L, "hello");
        ChatFanoutEvent event = new ChatFanoutEvent(94L, response(), 1, Map.of(AppLanguage.KO, List.of(11L)), List.of(), quote, null);
        ChatMessage revoked = ChatMessage.builder().id(500L).revokedAt(Instant.now()).build();
        ChatMessage reEdited = ChatMessage.builder().id(500L).editedAt(Instant.now()).build();
        given(chatMessageRepository.findById(500L)).willReturn(Optional.of(revoked), Optional.of(reEdited));

        listener.handleChatFanout(event);
        listener.handleChatFanout(event);

        verifyNoInteractions(quoteTranslator, notificationService);
    }

    private ChatFanoutEvent event(Long... notificationIds) {
        return new ChatFanoutEvent(94L, response(), notificationIds.length,
                Map.of(AppLanguage.EN, List.of(notificationIds)), List.of(), null, null);
    }

    private static ChatMessageRes response() {
        return ChatMessageRes.builder()
                .id(500L).roomId(94L).senderId(1L).content("hello").messageType(COMMON).build();
    }
}
