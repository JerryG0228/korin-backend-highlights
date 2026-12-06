package maru.global.ws.interceptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import maru.domain.chat.dto.response.group_chat.GroupDeleteInfo;
import maru.domain.chat.dto.response.group_chat.GroupKickInfo;
import maru.domain.chat.entity.ChatRoom;
import maru.domain.chat.entity.group_chat.GroupChatRoom;
import maru.domain.chat.repository.ChatRoomRepository;
import maru.domain.chat.repository.group_chat.GroupChatBanRepository;
import maru.global.response.ApiResult;
import maru.global.response.exception.GeneralException;
import maru.global.response.status.ErrorStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.simp.user.SimpSession;
import org.springframework.messaging.simp.user.SimpSubscription;
import org.springframework.messaging.simp.user.SimpUser;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.socket.messaging.StompSubProtocolErrorHandler;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SUBSCRIBE 거절 시 ERROR를 보내면 같은 연결의 정상 구독까지 끊긴다.
 * 방 토픽에 오류를 메시지로 보내면 3.0.0 앱이 이를 채팅으로 읽다 실패하므로,
 * 그룹방 멤버십 변경은 해당 세션의 group-kick 또는 group-delete 구독으로 알린다.
 * 그 밖의 목적지에는 거절된 구독 ID로 MESSAGE를 보낸다. 인증에 실패한 CONNECT는 연결을 닫는다.
 */
@Slf4j
@Component
public class WsStompErrorHandler extends StompSubProtocolErrorHandler {

    private static final Pattern ROOM_TOPIC = Pattern.compile("/topic/chat/room/([^/]+)");
    private static final String GROUP_KICK_QUEUE = "/user/queue/group-kick";
    private static final String GROUP_DELETE_QUEUE = "/user/queue/group-delete";

    private final ObjectMapper objectMapper;
    private final ChatRoomRepository chatRoomRepository;
    private final GroupChatBanRepository groupChatBanRepository;
    private final SimpUserRegistry userRegistry;

    // userRegistry 는 브로커 설정이 만들고, 그 설정은 이 핸들러를 받는 WebSocketConfig 를 기다린다. @Lazy 로 순환을 끊는다.
    public WsStompErrorHandler(ObjectMapper objectMapper, ChatRoomRepository chatRoomRepository,
                               GroupChatBanRepository groupChatBanRepository, @Lazy SimpUserRegistry userRegistry) {
        this.objectMapper = objectMapper;
        this.chatRoomRepository = chatRoomRepository;
        this.groupChatBanRepository = groupChatBanRepository;
        this.userRegistry = userRegistry;
    }

    @Override
    public Message<byte[]> handleClientMessageProcessingError(Message<byte[]> clientMessage, Throwable ex) {
        if (clientMessage == null) {
            return super.handleClientMessageProcessingError(null, ex);
        }

        StompHeaderAccessor request = StompHeaderAccessor.wrap(clientMessage);
        if (request.getCommand() != StompCommand.SUBSCRIBE) {
            return super.handleClientMessageProcessingError(clientMessage, ex);
        }

        ErrorStatus status = resolveStatus(ex);
        log.warn("STOMP 구독 거절 - sessionId: {}, destination: {}, code: {}",
                request.getSessionId(), request.getDestination(), status.getCode());

        Matcher roomTopic = ROOM_TOPIC.matcher(String.valueOf(request.getDestination()));
        if (!roomTopic.matches()) {
            return toMessageFrame(request, status);
        }
        if (status != ErrorStatus.CHAT_MEMBER_NOT_EXIST || !roomTopic.group(1).matches("\\d+")) {
            return null;
        }
        return toRemovedFrame(request, Long.valueOf(roomTopic.group(1)));
    }

    /**
     * 멤버가 아니라서 거절된 방 토픽 구독을, 그 세션의 group-kick·group-delete 구독으로 알린다.
     * 브로커로 보내지 않고 이 답으로 세션에 바로 쓴다. 큐 구독의 브로커 등록은 실행기에서 따로 돌아,
     * 재연결 직후처럼 두 SUBSCRIBE 가 붙어 오면 브로커로 보낸 프레임이 아직 없는 구독을 지나칠 수 있다.
     */
    private Message<byte[]> toRemovedFrame(StompHeaderAccessor request, Long roomId) {
        Principal user = request.getUser();
        if (user == null) {
            return null;
        }
        try {
            ChatRoom room = chatRoomRepository.findById(roomId).orElse(null);
            String queue;
            Object body;
            if (room == null) {
                // 지워진 방은 조회되지 않는다(@SQLRestriction). REST 방 상세의 404 와 같은 경우다.
                queue = GROUP_DELETE_QUEUE;
                body = GroupDeleteInfo.builder().roomId(roomId).build();
            } else if (room instanceof GroupChatRoom groupRoom) {
                boolean banned = groupChatBanRepository.existsByChatRoomAndMemberId(groupRoom, Long.valueOf(user.getName()));
                queue = GROUP_KICK_QUEUE;
                body = GroupKickInfo.builder().roomId(roomId)
                        .reason(banned ? GroupKickInfo.Reason.KICKED : GroupKickInfo.Reason.NOT_MEMBER).build();
            } else {
                return null;
            }

            String subscriptionId = subscriptionId(user, request.getSessionId(), queue);
            if (subscriptionId == null) {
                return null;
            }
            return messageFrame(request.getSessionId(), subscriptionId, queue, objectMapper.writeValueAsBytes(body));
        } catch (Exception e) {
            // 여기서 던지면 연결이 끊긴다. 알림 없이 거절만 남긴다.
            log.error("구독 거절 알림 실패 - roomId: {}", roomId, e);
            return null;
        }
    }

    private String subscriptionId(Principal user, String sessionId, String destination) {
        SimpUser simpUser = userRegistry.getUser(user.getName());
        SimpSession session = simpUser == null ? null : simpUser.getSession(sessionId);
        if (session == null) {
            return null;
        }
        return session.getSubscriptions().stream()
                .filter(subscription -> destination.equals(subscription.getDestination()))
                .map(SimpSubscription::getId)
                .findFirst()
                .orElse(null);
    }

    /**
     * 거절 사유를 MESSAGE 프레임으로 만든다. 본문은 HTTP 에러와 같은 {@link ApiResult} 모양이라
     * 클라이언트가 응답 파싱을 한 벌만 유지하면 된다.
     */
    private Message<byte[]> toMessageFrame(StompHeaderAccessor request, ErrorStatus status) {
        return messageFrame(request.getSessionId(), request.getSubscriptionId(), request.getDestination(), toJson(status));
    }

    private Message<byte[]> messageFrame(String sessionId, String subscriptionId, String destination, byte[] body) {
        StompHeaderAccessor response = StompHeaderAccessor.create(StompCommand.MESSAGE);
        response.setSessionId(sessionId);
        response.setSubscriptionId(subscriptionId);
        response.setDestination(destination);
        response.setContentType(MimeTypeUtils.APPLICATION_JSON);
        response.setNativeHeader("message-id", UUID.randomUUID().toString());
        response.setLeaveMutable(true);

        return MessageBuilder.createMessage(body, response.getMessageHeaders());
    }

    private byte[] toJson(ErrorStatus status) {
        try {
            return objectMapper.writeValueAsBytes(ApiResult.onFailure(status, null));
        } catch (Exception e) {
            // 직렬화까지 실패하면 코드만이라도 알린다. 여기서 또 던지면 연결이 끊긴다.
            log.error("구독 거절 응답 직렬화 실패", e);
            return ("{\"isSuccess\":false,\"code\":\"" + status.getCode() + "\"}")
                    .getBytes(StandardCharsets.UTF_8);
        }
    }

    /** 채널 예외는 MessageDeliveryException 등으로 한 번 감싸여 오므로 원인을 따라간다. */
    private ErrorStatus resolveStatus(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof GeneralException general) {
                return general.getErrorStatus();
            }
            if (t == t.getCause()) {
                break;
            }
        }
        return ErrorStatus.INTERNAL_SERVER_ERROR;
    }
}
