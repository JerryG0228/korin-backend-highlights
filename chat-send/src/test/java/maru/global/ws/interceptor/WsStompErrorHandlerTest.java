package maru.global.ws.interceptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import maru.domain.chat.repository.ChatRoomRepository;
import maru.domain.chat.repository.group_chat.GroupChatBanRepository;
import maru.global.response.exception.GeneralException;
import maru.global.response.status.ErrorStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.messaging.support.MessageBuilder;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class WsStompErrorHandlerTest {

    // 방 토픽 거절이 실제로 무엇을 보내는지는 RoomTopicSubscribeRejectionWireTest 가 실제 연결로 본다.
    private final WsStompErrorHandler handler = new WsStompErrorHandler(new ObjectMapper(),
            mock(ChatRoomRepository.class), mock(GroupChatBanRepository.class), mock(SimpUserRegistry.class));

    @Test
    @DisplayName("하위 토픽 구독 거절은 MESSAGE 프레임으로 내려간다 — ERROR 면 연결이 끊긴다")
    void subscribeRejectionDoesNotCloseConnection() {
        Message<byte[]> subscribe = clientFrame(StompCommand.SUBSCRIBE, "sub-3", "/topic/chat/room/94/events");

        // 채널 예외는 실제로도 MessageDeliveryException 에 감싸여 전달된다
        Message<byte[]> response = handler.handleClientMessageProcessingError(
                subscribe,
                new MessageDeliveryException(subscribe, "rejected",
                        new GeneralException(ErrorStatus.GROUP_CHAT_UNIVERSITY_ONLY)));

        StompHeaderAccessor out = StompHeaderAccessor.wrap(response);
        assertThat(out.getCommand()).isEqualTo(StompCommand.MESSAGE);
        // 거절된 구독 id 로 돌려줘야 클라이언트가 방금 건 구독의 콜백으로 받는다
        assertThat(out.getSubscriptionId()).isEqualTo("sub-3");
        assertThat(out.getDestination()).isEqualTo("/topic/chat/room/94/events");
        assertThat(new String(response.getPayload(), StandardCharsets.UTF_8))
                .contains(ErrorStatus.GROUP_CHAT_UNIVERSITY_ONLY.getCode());
    }

    @Test
    @DisplayName("방 토픽 구독 거절은 그 구독으로 아무것도 보내지 않는다 — 3.0.0 앱이 메시지로 읽는다")
    void roomTopicRejectionSendsNothingOnThatSubscription() {
        Message<byte[]> subscribe = clientFrame(StompCommand.SUBSCRIBE, "sub-3", "/topic/chat/room/94");

        Message<byte[]> response = handler.handleClientMessageProcessingError(
                subscribe, new GeneralException(ErrorStatus.GROUP_CHAT_UNIVERSITY_ONLY));

        assertThat(response).isNull();
    }

    @Test
    @DisplayName("CONNECT 실패는 기존대로 ERROR 프레임 — 인증 안 된 세션은 끊는다")
    void connectFailureStillClosesConnection() {
        Message<byte[]> connect = clientFrame(StompCommand.CONNECT, null, null);

        Message<byte[]> response = handler.handleClientMessageProcessingError(
                connect, new GeneralException(ErrorStatus.INVALID_TOKEN));

        assertThat(StompHeaderAccessor.wrap(response).getCommand()).isEqualTo(StompCommand.ERROR);
    }

    private Message<byte[]> clientFrame(StompCommand command, String subscriptionId, String destination) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setSessionId("session-1");
        if (subscriptionId != null) {
            accessor.setSubscriptionId(subscriptionId);
        }
        if (destination != null) {
            accessor.setDestination(destination);
        }
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
