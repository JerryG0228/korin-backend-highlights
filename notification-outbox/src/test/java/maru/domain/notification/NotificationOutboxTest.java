package maru.domain.notification;

import maru.domain.chat.dto.request.ChatMessageReq;
import maru.domain.chat.entity.ChatMember;
import maru.domain.chat.entity.group_chat.GroupChatRoom;
import maru.domain.chat.enums.GroupChatCategory;
import maru.domain.chat.enums.MessageType;
import maru.domain.chat.repository.ChatMemberRepository;
import maru.domain.chat.repository.ChatRoomRepository;
import maru.domain.member.entity.Member;
import maru.domain.member.enums.AuthProvider;
import maru.domain.member.repository.MemberRepository;
import maru.domain.notification.repository.NotificationRepository;
import maru.domain.notification.service.NotificationRetryScheduler;
import maru.domain.notification.service.NotificationService;
import maru.domain.profile.entity.Profile;
import maru.domain.profile.enums.Gender;
import maru.domain.profile.enums.MemberStatus;
import maru.domain.profile.repository.ProfileRepository;
import maru.global.push.service.interfaces.PushNotifier;
import maru.global.ws.service.WsChatService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;

import java.security.Principal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static maru.domain.notification.enums.NotifType.CHAT_NOTIFICATION;
import static maru.domain.notification.enums.NotifType.MEETUP_REMINDER_NOTIFICATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

/**
 * 알림 유실 방지. {@code notification} 행은 메시지 저장과 같은 트랜잭션에서 만들어지고,
 * 발송은 커밋 이후에 나간다. 그 사이에 서버가 죽으면 {@code is_sent = false} 인 행이 남고
 * 보정 워커가 그것만 골라 다시 내보낸다.
 */
@SpringBootTest
@Transactional
@DisplayName("알림 아웃박스")
class NotificationOutboxTest {

    @Autowired private WsChatService wsChatService;
    @Autowired private NotificationRetryScheduler retryScheduler;
    @Autowired private NotificationService notificationService;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private ChatRoomRepository chatRoomRepository;
    @Autowired private ChatMemberRepository chatMemberRepository;
    @Autowired private EntityManager entityManager;

    @MockitoBean private SimpMessagingTemplate messagingTemplate;
    @MockitoBean private PushNotifier pushNotifier;

    private Member sender;
    private Member receiver;
    private GroupChatRoom room;

    @BeforeEach
    void setUp() {
        sender = saveMember("outbox-sender");
        receiver = saveMember("outbox-receiver");
        entityManager.flush();
        entityManager.clear();
        sender = memberRepository.findById(sender.getId()).orElseThrow();
        receiver = memberRepository.findById(receiver.getId()).orElseThrow();

        room = (GroupChatRoom) chatRoomRepository.save(new GroupChatRoom(
                "outbox room", GroupChatCategory.FREE_CHAT, "desc", null, 10, sender.getId()));
        chatMemberRepository.save(new ChatMember(sender, room));
        chatMemberRepository.save(new ChatMember(receiver, room));

        // type 은 discriminator 라 새로 만든 객체에는 없다. 비우고 다시 읽어야 채워진다.
        entityManager.flush();
        entityManager.clear();
        sender = memberRepository.findById(sender.getId()).orElseThrow();
        receiver = memberRepository.findById(receiver.getId()).orElseThrow();
        room = (GroupChatRoom) chatRoomRepository.findById(room.getId()).orElseThrow();
    }

    @Test
    @DisplayName("메시지가 저장되면 알림 행도 같은 트랜잭션에 이미 있다")
    void notificationRowExistsWithinMessageTransaction() {
        // 이 테스트는 롤백되므로 AFTER_COMMIT 리스너가 돌지 않는다.
        // 그래도 행이 보인다면 저장이 메시지 트랜잭션 안에서 끝났다는 뜻이다.
        Principal principal = () -> String.valueOf(sender.getId());

        wsChatService.sendMessage(
                new ChatMessageReq(room.getId(), "outbox hello", MessageType.COMMON), principal);

        List<Notification> saved = notificationRepository.findAll();

        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).getType()).isEqualTo(CHAT_NOTIFICATION);
        assertThat(saved.get(0).getReceiverId()).isEqualTo(receiver.getId());
        assertThat(saved.get(0).getIsSent()).isFalse();
    }

    @Test
    @DisplayName("워커는 못 보낸 채로 묵은 것만 골라 다시 내보낸다")
    void retrySchedulerPicksOnlyStaleUnsent() {
        Long stale = saveAged(Instant.now().minus(3, ChronoUnit.MINUTES), false);
        saveAged(Instant.now(), false);                                    // 너무 최근 — 발송 중일 수 있다
        saveAged(Instant.now().minus(3, ChronoUnit.MINUTES), true);         // 이미 보냄
        saveAged(Instant.now().minus(30, ChronoUnit.MINUTES), false);       // 너무 오래됨 — 포기

        retryScheduler.resendUnsent();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Notification>> captor = ArgumentCaptor.forClass(List.class);
        verify(pushNotifier).publishAll(captor.capture());
        assertThat(captor.getValue()).extracting(Notification::getId).containsExactly(stale);
    }

    @Test
    @DisplayName("마감이 있는 행은 5분이 지나도 마감 전이면 다시 내보내고, 마감이 지난 행은 내보내지 않는다")
    void retrySchedulerResendsUntilExpiry() {
        Instant tenMinutesAgo = Instant.now().minus(10, ChronoUnit.MINUTES);
        Long open = saveAged(tenMinutesAgo, false, Instant.now().plus(1, ChronoUnit.HOURS));
        saveAged(tenMinutesAgo, false, Instant.now().minus(1, ChronoUnit.MINUTES));        // 마감 지남
        saveAged(Instant.now().minus(26, ChronoUnit.HOURS), false, Instant.now().plus(1, ChronoUnit.HOURS)); // 창 밖
        saveAged(tenMinutesAgo, false, null);                                                // 마감 없음 — 5분 규칙으로 포기

        retryScheduler.resendUnsent();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Notification>> captor = ArgumentCaptor.forClass(List.class);
        verify(pushNotifier).publishAll(captor.capture());
        assertThat(captor.getValue()).extracting(Notification::getId).containsExactly(open);
    }

    @Test
    @DisplayName("닫힌 행은 정상 경로에서도 보내지 않는다")
    void deliverSavedSkipsExpiredRows() {
        Long open = saveAged(Instant.now(), false);
        Long closed = saveAged(Instant.now(), false);
        notificationRepository.expireUnsent(List.of(closed), Instant.now());
        entityManager.clear();

        notificationService.deliverSaved(List.of(open, closed));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Notification>> captor = ArgumentCaptor.forClass(List.class);
        verify(pushNotifier).publishAll(captor.capture());
        assertThat(captor.getValue()).extracting(Notification::getId).containsExactly(open);
    }

    private Long saveAged(Instant createdAt, boolean sent) {
        return saveAged(createdAt, sent, null);
    }

    /**
     * {@code createdAt} 은 {@code @CreatedDate} 가 채우고 {@code updatable = false} 라
     * 엔티티를 고쳐도 반영되지 않는다. 나이에 따른 선별이 검증 대상이라 여기서만 직접 밀어 넣는다.
     */
    private Long saveAged(Instant createdAt, boolean sent, Instant expiresAt) {
        Notification notification = new Notification(
                sender.getId(), receiver.getId(), room.getId(), 1L,
                expiresAt == null ? CHAT_NOTIFICATION : MEETUP_REMINDER_NOTIFICATION, "title", "body", null);
        if (sent) {
            notification.markSent();
        }
        notification.expireAt(expiresAt);
        Long id = notificationRepository.save(notification).getId();
        entityManager.flush();
        entityManager.createNativeQuery("UPDATE notification SET created_at = ?1 WHERE id = ?2")
                .setParameter(1, createdAt)
                .setParameter(2, id)
                .executeUpdate();
        entityManager.clear();
        return id;
    }

    private Member saveMember(String key) {
        Member member = memberRepository.save(Member.builder()
                .provider(AuthProvider.EMAIL)
                .providerId(key)
                .email(key + "@test.com")
                .build());
        profileRepository.save(Profile.builder()
                .member(member)
                .nickname(key)
                .birthDate(LocalDate.of(2000, 1, 1))
                .gender(Gender.MALE)
                .nationCode("KR")
                .status(MemberStatus.KOREAN_STUDENT)
                .build());
        return member;
    }
}
