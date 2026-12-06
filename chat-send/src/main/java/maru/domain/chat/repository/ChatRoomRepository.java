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

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT r FROM ChatRoom r
            WHERE r.id = :roomId
            """)
    Optional<ChatRoom> findByIdForUpdate(@Param("roomId") Long roomId);

    /** 커밋 뒤 방 목록을 갱신할 때, 이 메시지가 여전히 마지막인 경우에만 미리보기를 읽는다. */
    @Query("""
            SELECT r.currentMessagePreview AS preview, r.currentMessageType AS type
            FROM ChatRoom r WHERE r.id = :roomId AND r.currentMessageId = :messageId
            """)
    Optional<CurrentPreviewProjection> findCurrentPreview(@Param("roomId") Long roomId, @Param("messageId") Long messageId);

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
