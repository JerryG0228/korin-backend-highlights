// 발췌 범위: send

        return send(member, chatMsgInfo, true, false, null);
    }

    private ChatMessage send(Member member, ChatMessageReq chatMsgInfo, boolean rejoinLeftDirectMember,
                             boolean sentFromRoom, Long inheritedHiddenFrom) throws JsonProcessingException {

        Profile senderProfile = profileRepository.findByMember(member)
                .orElseThrow(() -> new GeneralException(MEMBER_NOT_FOUND));

        // 같은 방에 동시에 INSERT하면 두 트랜잭션이 방 행의 공유 락을 잡고 서로 쓰기 락을 기다릴 수 있다.
        // 마지막 메시지를 갱신할 때 락을 승격할 필요가 없도록 여기서 쓰기 락을 먼저 잡는다.
        ChatRoom chatRoom = chatRoomRepository.findByIdForUpdate(chatMsgInfo.getRoomId())
                .orElseThrow(() -> new GeneralException(CHAT_ROOM_NOT_FOUND));

        ChatMember chatMember = chatMemberRepository.findByMemberAndChatRoom(member, chatRoom)
                .orElseThrow(() -> new GeneralException(CHAT_MEMBER_NOT_FOUND));
        // 그룹방을 나간 멤버의 발언을 막되, 퇴장 직후 그 멤버 이름으로 남기는 시스템 메시지는 허용한다.
        if (!chatMsgInfo.getMessageType().isSystemGenerated() && isGroupNonMember(chatRoom, chatMember)) {
            throw new GeneralException(CHAT_MEMBER_NOT_EXIST);
        }

        ChatMessage replyToMessage = validateReplyToMessage(chatMsgInfo.getReplyToMessageId(), chatRoom, chatMember);
        Long targetId = announcementTargetIdOrNull(chatRoom.getId(), chatMsgInfo);

        ChatMember otherMember = roomTypeOf(chatRoom) == DIRECT
                ? chatMemberRepository.findOtherMember(chatRoom, member)
                        .orElseThrow(() -> new GeneralException(CHAT_MEMBER_NOT_FOUND))
                : null;
        // 일반 회원이 운영팀 호스트에게 먼저 말을 거는 경우만 막고 시스템 안내는 허용한다.
        if (rejoinLeftDirectMember && otherMember != null
                && otherMember.getMember().isHostAccount() && !member.isHostAccount()) {
            // 앱이 해당 방의 입력창만 닫을 수 있도록 오류에 roomId를 싣는다.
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

            if (rejoinLeftDirectMember && otherMember != null && otherMember.getLeftAt() != null) {
                otherMember.join(newMsg.getId());
                otherMember.updateLastReadMessageId(newMsg.getId() - 1);
            }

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

