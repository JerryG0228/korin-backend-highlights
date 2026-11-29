// 발췌: ChatService.java 중 send(...) 메서드만 옮겼다. 나머지 메서드와 import 는 생략. 빌드용이 아니라 읽는 자료다.

        return send(member, chatMsgInfo, true, false, null);
    }

    private ChatMessage send(Member member, ChatMessageReq chatMsgInfo, boolean rejoinLeftDirectMember,
                             boolean sentFromRoom, Long inheritedHiddenFrom) throws JsonProcessingException {

        Profile senderProfile = profileRepository.findByMember(member)
                .orElseThrow(() -> new GeneralException(MEMBER_NOT_FOUND));

        // 처음부터 쓰기 락을 잡는다. 아래 chat_message INSERT 가 외래키 때문에 이 행에 공유 락을
        // 걸고, 그다음 updateCurrentMessage 가 같은 행에 쓰기 락을 요구한다. 둘이 동시에 오면
        // 서로의 공유 락 때문에 승격하지 못해 데드락이 났다(같은 방에 두 명이 거의 동시에 보내면 발생).
        // 여기서 먼저 잡아 두면 승격 자체가 없어진다.
        ChatRoom chatRoom = chatRoomRepository.findByIdForUpdate(chatMsgInfo.getRoomId())
                .orElseThrow(() -> new GeneralException(CHAT_ROOM_NOT_FOUND));

        ChatMember chatMember = chatMemberRepository.findByMemberAndChatRoom(member, chatRoom)
                .orElseThrow(() -> new GeneralException(CHAT_MEMBER_NOT_FOUND));
        // 그룹방은 나간(강퇴 포함) 멤버가 회원이 보내는 메시지를 쓸 수 없다. 1:1 은 나가도 상대가 차단하지 않았으면
        // 보낼 수 있는 기존 정책을 따른다. 시스템 메시지는 제외한다 — "X left" 는 나간 직후 그 멤버 이름으로 남긴다.
        if (!chatMsgInfo.getMessageType().isSystemGenerated() && isGroupNonMember(chatRoom, chatMember)) {
            throw new GeneralException(CHAT_MEMBER_NOT_EXIST);
        }

        ChatMessage replyToMessage = validateReplyToMessage(chatMsgInfo.getReplyToMessageId(), chatRoom, chatMember);
        Long targetId = announcementTargetIdOrNull(chatRoom.getId(), chatMsgInfo);

        // 1:1 상대가 나를 차단했으면 그 상대에게서 가린다(API 28). 모든 보내기가 여기를 지나 종류와 경로에 상관없이 같다.
        ChatMember otherMember = roomTypeOf(chatRoom) == DIRECT
                ? chatMemberRepository.findOtherMember(chatRoom, member)
                        .orElseThrow(() -> new GeneralException(CHAT_MEMBER_NOT_FOUND))
                : null;
        // 회원은 운영팀 호스트에게 1:1 로 말을 걸 수 없다. 보내기·템플릿·전달·예약·투표·일정·공지 생성이 모두 여기를 지난다.
        // 말을 거는 메시지(rejoinLeftDirectMember)만 막는다. 마감 결과·당일 안내·나감 안내는 그대로 남는다. 호스트가 보내는 것은 막지 않는다
        if (rejoinLeftDirectMember && otherMember != null
                && otherMember.getMember().isHostAccount() && !member.isHostAccount()) {
            // WS /user/queue/errors 는 방을 모른다. 어느 방의 입력창을 끌지 앱이 알게 roomId 를 싣는다
            throw new GeneralException(CHAT_HOST_NOT_MESSAGEABLE, Map.of("roomId", chatRoom.getId()));
        }
        Long hiddenFromMemberId = otherMember != null
                && blockService.isBlockedBy(otherMember.getMember().getId(), member.getId())
                ? otherMember.getMember().getId() : null;
        // 그림자 메시지에 단 답장은 원문 인용을 싣는다. 차단을 푼 뒤에도 그 인용이 가린 사람에게 가지 않게 표시를 이어받는다.
        if (hiddenFromMemberId == null && replyToMessage != null) {
            hiddenFromMemberId = replyToMessage.getHiddenFromMemberId();
        }
        if (hiddenFromMemberId == null) {
            hiddenFromMemberId = inheritedHiddenFrom;
        }

        String content = chatMsgInfo.getMessageType() == IMAGE
                ? objectMapper.writeValueAsString(chatMsgInfo.getImages())
                : chatMsgInfo.getContent();

        ChatMessage sendMsg = ChatMessage.builder()
                .chatRoom(chatRoom)
                .member(member)
                .senderNickname(senderProfile.getNickname())
                .senderCountry(senderProfile.getNationCode())
                .content(content)
                .type(chatMsgInfo.getMessageType())
                .announcementType(chatMsgInfo.getAnnouncementType())
                .targetId(targetId)
                .replyToMessage(replyToMessage)
                .hiddenFromMemberId(hiddenFromMemberId)
                .build();
        ChatMessage newMsg = chatMessageRepository.save(sendMsg);

        // 그림자 메시지는 두 사람이 함께 쓰는 방 행(마지막 메시지)·상대의 안 읽은 수·나간 상대 되살리기를 건드리지 않는다.
        // 보낸 사람의 방 목록은 getChatRoomList 가 따로 덧입힌다.
        if (hiddenFromMemberId == null) {
            chatRoom.updateCurrentMessage(newMsg);
            chatRoomRepository.save(chatRoom);

            // 받는 사람 채팅방 참여시키기 (1:1만)
            if (rejoinLeftDirectMember && otherMember != null && otherMember.getLeftAt() != null) {
                otherMember.join(newMsg.getId());
                otherMember.updateLastReadMessageId(newMsg.getId() - 1);
            }

            // 안 읽은 메세지 PLUS 벌크 처리
            if (!chatMsgInfo.getMessageType().isSystemGenerated()) {
                chatMemberRepository.increaseUnreadForRoomExceptSender(chatMsgInfo.getRoomId(), member.getId());
            }
        }

        // 방 목록 실시간 갱신(/user/queue/chat/room-update). 시스템 메시지를 포함해 모든 메시지가 여기를 지난다.
        // 대상 조회와 발송은 커밋 이후 ChatRoomUpdateListener 가 한다 — 여기서는 쿼리를 늘리지 않는다.
        String preview = hiddenFromMemberId == null ? chatRoom.getCurrentMessagePreview() : ChatRoom.previewOf(newMsg);
        MessageType previewType = hiddenFromMemberId == null ? chatRoom.getCurrentMessageType() : newMsg.getType();
        eventPublisher.publishEvent(new ChatRoomUpdateEvent(
                chatRoom.getId(),
                roomTypeOf(chatRoom),
                sentFromRoom ? member.getId() : null,
                chatMsgInfo.getMessageType().isSystemGenerated(),
                preview,
                ChatSystemText.parse(previewType, preview).orElse(null),
                hiddenFromMemberId == null ? chatRoom.getCurrentMessageAt() : newMsg.getCreatedAt(),
                newMsg.getId(),
                hiddenFromMemberId
        ));

        return newMsg;
    }

