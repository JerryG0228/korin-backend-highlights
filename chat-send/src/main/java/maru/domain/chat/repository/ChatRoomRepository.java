package maru.domain.chat.repository;

import jakarta.persistence.LockModeType;
import maru.domain.chat.dto.projection.ChatRoomListProjection;
import maru.domain.chat.dto.projection.CurrentPreviewProjection;
import maru.domain.chat.entity.ChatRoom;
import maru.domain.member.entity.Member;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ChatRoomRepository extends JpaRepository<ChatRoom, Long> {

    // 공지 작성 등 동시성 제어가 필요한 지점에서 사용 (그룹/1:1 공통)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT r FROM ChatRoom r
            WHERE r.id = :roomId
            """)
    Optional<ChatRoom> findByIdForUpdate(@Param("roomId") Long roomId);

    /** 이 메시지가 아직 방의 마지막이면 지금 미리보기와 그 타입(코드를 되읽는 데 쓴다). 커밋 뒤 방 목록 갱신을 보내기 직전에 값만 다시 읽는다(API 7.3). */
    @Query("""
            SELECT r.currentMessagePreview AS preview, r.currentMessageType AS type
            FROM ChatRoom r WHERE r.id = :roomId AND r.currentMessageId = :messageId
            """)
    Optional<CurrentPreviewProjection> findCurrentPreview(@Param("roomId") Long roomId, @Param("messageId") Long messageId);

    // 특정 유저가 속한 채팅방 목록 조회 (1:1 + 그룹 통합)
    @Query("""
            SELECT
                r.id as roomId,
                r.type as type,
                CASE
                    WHEN r.type = 'DIRECT' AND om.deletedAt IS NOT NULL THEN
                        null
                    ELSE op.nationCode
                END as country,
                TREAT(r AS GroupChatRoom).profileImageKey as profileImageKey,
                TREAT(r AS GroupChatRoom).category as category,
                TREAT(r AS GroupChatRoom).topicCategory as topicCategory,
                CASE
                    WHEN r.type = 'DIRECT' AND op.deletedAt IS NULL THEN
                        op.profileImageKey
                    ELSE null
                END as otherProfileImageKey,
                om.hostBadge as otherHostBadge,
                CASE
                    WHEN r.type = 'DIRECT' THEN
                        COALESCE(op.nickname, 'Unknown')
                    ELSE COALESCE(r.title, 'GROUP CHAT')
                END as title,
                CASE
                    WHEN my.startVisibleMessageId > r.currentMessageId THEN
                        null
                    ELSE r.currentMessagePreview
                END as currentMessagePreview,
                r.currentMessageType as currentMessageType,
                CASE
                    WHEN my.startVisibleMessageId > r.currentMessageId THEN
                        null
                    ELSE r.currentMessageAt
                END as currentMessageAt,
                my.unreadCount as unreadCount,
                my.notificationEnabled as notificationEnabled,
                my.pinnedAt as pinnedAt,
                my.archivedAt as archivedAt
            FROM ChatMember my
            JOIN my.chatRoom r
            LEFT JOIN ChatMember other
            ON other.chatRoom = r AND other.member <> :member AND r.type = 'DIRECT'
            LEFT JOIN other.member om
            LEFT JOIN om.profile op
            WHERE my.member = :member
            AND my.leftAt IS NULL
            ORDER BY
                CASE WHEN r.currentMessageAt IS NULL THEN 1 ELSE 0 END ASC,
                r.currentMessageAt DESC
            """)
    List<ChatRoomListProjection> findRoomListTuplesByMember(Member member);

}
