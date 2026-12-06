// 발췌: GroupChatService.java 중 방을 만드는 트랜잭션 블록과 업로드 정리 메서드만. 원 레포 67e33e09 기준 198~254, 288~297줄. 나머지는 생략. 빌드용이 아니라 읽는 자료다.

        // S3 업로드는 트랜잭션 밖에서 먼저 한다. 안에서 하면 번개의 회원 행 락이 느린 업로드 내내 잡혀
        // 같은 회원의 다른 쓰기(채팅 전송의 FK 공유 락 등)가 기다린다. 방 id 가 아직 없어 개설자 id 경로에 올린다
        // (키는 불투명 값으로만 쓰이고 경로를 해석하는 곳은 없다). 업로드가 실패하면 아무것도 만들지 않는다.
        String profileImageKey = profileFormat != null ? uploadImage(host.getId(), profileImage, profileFormat) : null;

        // 번개 푸시는 방이 실제로 커밋된 뒤에만 나가야 한다(롤백된 방의 푸시를 보내면 안 됨).
        // 그래서 @Transactional 대신 트랜잭션을 이 블록으로 좁히고, 커밋 이후에 푸시를 부른다.
        GroupChatRoom savedRoom;
        try {
            savedRoom = newWriteTransaction().execute(status -> {
                if (flashMeetup) {
                    // 반드시 이 트랜잭션의 첫 문장이어야 한다(메서드 주석 참고).
                    checkFlashMeetupWeeklyQuota(host, now);
                }
                if (firstInTransaction != null) {
                    firstInTransaction.run();
                }

                GroupChatRoom room = new GroupChatRoom(
                        req.getTitle(),
                        req.getCategory(),
                        req.getDescription(),
                        profileImageKey,
                        maxMembers,
                        host.getId()
                );
                room.updatePassword(joinCode);
                GroupChatRoom saved = groupChatRoomRepository.save(room);

                if (flashMeetup) {
                    saved.markAsFlashMeetup(req.getMeetAt(), req.getMeetPlace());
                    saved.applyPlace(PlaceFields.NONE.next(true, req.getPlaceId(), req.getPlacePin(), placeLookup.coordinates())
                            .withRegion(placeLookup.region(), req.getMeetPlace() != null && !req.getMeetPlace().isBlank()));
                    saved.changePlaceDetail(placeDetail);
                    saved.applyMeetingPoint(meetingPoint);
                    saved.updateTopicCategory(req.getTopicCategory());
                }

                // 요청에서 온 회원은 분리된 엔티티다. 그대로 멤버 행에 넣으면 뒤따르는 작업이 같은 트랜잭션에서 그 멤버 행을 다시 조회할 때
                // Hibernate 가 실패한다. 뒤따르는 작업이 있을 때만 회원을 이 트랜잭션에서 읽는다
                Member roomHost = inSameTransaction == null ? host : memberRepository.findById(host.getId())
                        .orElseThrow(() -> new GeneralException(MEMBER_NOT_FOUND));
                ChatMember hostMember = new ChatMember(roomHost, saved);
                chatMemberRepository.save(hostMember);

                sendSystemMessage(roomHost, saved, ChatSystemText.GROUP_CREATED);
                if (inSameTransaction != null) {
                    inSameTransaction.accept(saved, roomHost);
                }

                return saved;
            });
        } catch (RuntimeException e) {
            // 한도 초과·DB 오류로 방이 안 만들어졌으면 먼저 올린 이미지를 지운다(실패해도 원래 오류를 낸다).
            deleteUploadedQuietly(profileImageKey);
            throw e;
        }

    // ... (생략)

    private void deleteUploadedQuietly(String key) {
        if (key == null) {
            return;
        }
        try {
            s3Uploader.deleteFile(key);
        } catch (Exception e) {
            log.warn("그룹챗 생성 실패 후 업로드 이미지 정리 실패 key={}", key, e);
        }
    }
