// 발췌: WsNotificationService.java 중 sendNotificationToUser 앞부분만. 원 레포 67e33e09 기준 44~90줄. 나머지는 생략. 빌드용이 아니라 읽는 자료다.

    /**
     * 특정 사용자에게 알림 전송(인앱알림).
     * <p>
     * 중복 발송 여부는 넘겨받은 알림 자신의 상태로 판단한다. 예전에는
     * {@code findByTargetIdAndSubTargetId} 로 조회했는데, 채팅 알림은 targetId 가 roomId,
     * subTargetId 가 messageId 라 메시지 하나에 수신자 수만큼 행이 생긴다. 수신자 루프가 한 명씩
     * 저장하며 돌기 때문에 두 번째 온라인 수신자 차례부터 결과가 2행 이상이 되고,
     * {@code Optional} 반환이 {@code IncorrectResultSizeDataAccessException} 으로 터졌다.
     * 그 예외가 트랜잭션 안에서 터져 메시지 저장까지 롤백시켰다.
     * (운영 2026-09-09 14:55:40, 온라인 수신자 17명이 겹친 순간에 발생)
     */
    @Transactional
    public void sendNotificationToUser(Notification notification) {
        if (Boolean.TRUE.equals(notification.getIsSent())) return;

        try {
            Long receiverId = notification.getReceiverId();
            log.info("📤 인앱 알림 전송: receiverId ={}, type={}", receiverId, notification.getType());

            NotifMessage notifMessage = NotificationConverter.toNotifMessage(notification);

            if (notification.getType() == NotifType.CHAT_NOTIFICATION) {
                // 개인 큐로 전송: /user/{receiverId}/queue/chat/summary
                sendUpdateChatSummary(
                        notification, List.of(notification.getReceiverId()));
            } else if (notification.getType() == NotifType.ANNOUNCEMENT_NOTIFICATION) {
                // 토픽으로 공지: /topic/announcement
                messagingTemplate.convertAndSend(
                        ANNOUNCEMENT_TOPIC,
                        notification
                );
            } else {
                // 개인 큐로 전송: /user/{receiverId}/queue/inbox
                messagingTemplate.convertAndSendToUser(
                        String.valueOf(receiverId),
                        NOTIFICATION_QUEUE,
                        notifMessage
                );
            }

            // 보냄 처리
            notification.markSent();
            notificationRepository.save(notification);

            log.info("✅ 인앱 알림 생성 및 전송 완료: id={}", notification.getId());
        } catch (Exception e) {
            log.error("❌ 알림 전송 실패: {}", e.getMessage());
