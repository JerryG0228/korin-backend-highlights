// 원본 67e33e09 · 44~90줄 발췌

    /**
     * 메시지 하나에 수신자별 알림 행이 생겨 방 ID와 메시지 ID만으로는 한 행을 고를 수 없다.
     * 전달받은 행의 발송 상태를 확인한다.
     */
    @Transactional
    public void sendNotificationToUser(Notification notification) {
        if (Boolean.TRUE.equals(notification.getIsSent())) return;

        try {
            Long receiverId = notification.getReceiverId();
            log.info("📤 인앱 알림 전송: receiverId ={}, type={}", receiverId, notification.getType());

            NotifMessage notifMessage = NotificationConverter.toNotifMessage(notification);

            if (notification.getType() == NotifType.CHAT_NOTIFICATION) {
                sendUpdateChatSummary(
                        notification, List.of(notification.getReceiverId()));
            } else if (notification.getType() == NotifType.ANNOUNCEMENT_NOTIFICATION) {
                messagingTemplate.convertAndSend(
                        ANNOUNCEMENT_TOPIC,
                        notification
                );
            } else {
                messagingTemplate.convertAndSendToUser(
                        String.valueOf(receiverId),
                        NOTIFICATION_QUEUE,
                        notifMessage
                );
            }

            notification.markSent();
            notificationRepository.save(notification);

            log.info("✅ 인앱 알림 생성 및 전송 완료: id={}", notification.getId());
        } catch (Exception e) {
            log.error("❌ 알림 전송 실패: {}", e.getMessage());
