// 발췌: MeetupService.java 중 create(...) 메서드만. 원 레포 67e33e09 기준 575~623줄. 나머지는 생략. 빌드용이 아니라 읽는 자료다.

    /**
     * 그룹방과 그 방의 공개 일정을 한 트랜잭션에서 만든다. 일정이 실패하면 방도 만들지 않는다.
     * 일정은 방을 만든 트랜잭션 안에서 만들고, 정원은 방 정원 그대로다.
     * imageFormat 은 GroupChatService.coverFormat(image) 결과다(컨트롤러가 장소 조회 전에 판별).
     */
    public MeetupCreateRes create(Member me, MeetupCreateReq req, MultipartFile image, ImageFileFormat imageFormat,
                                  PlaceLookup place, PlaceLookup meeting) {
        if (req.category() == GroupChatCategory.FLASH_MEETUP && req.password() != null && !req.password().isBlank()) {
            throw new GeneralException(FLASH_MEETUP_PASSWORD_NOT_ALLOWED);
        }
        if (req.category() == null || req.category() == GroupChatCategory.FLASH_MEETUP) {
            throw new GeneralException(BAD_REQUEST);
        }
        // 방 제목 컬럼이 100자다. 방 INSERT 가 DB 오류로 끝나기 전에 일정 제목 규칙으로 먼저 거른다
        String title = req.title() == null ? "" : req.title().trim();
        if (title.isEmpty() || req.place() == null || req.place().isBlank()) {
            throw new GeneralException(SCHEDULE_EMPTY_FIELD);
        }
        if (title.length() > TITLE_MAX) {
            throw new GeneralException(SCHEDULE_TITLE_TOO_LONG);
        }
        // 옛 모집 Start 가 비밀번호 방을 거절하는 것과 같은 규칙이다(API 27.3)
        Long itemId = req.koreaListItemId();
        if (itemId != null && req.password() != null && !req.password().isBlank()) {
            throw new GeneralException(KOREA_LIST_POST_ROOM_MISMATCH);
        }

        GroupChatCreateReq roomReq = new GroupChatCreateReq();
        roomReq.setTitle(title);
        roomReq.setCategory(req.category());
        roomReq.setDescription(req.description());
        roomReq.setMaxMembers(req.maxMembers());
        roomReq.setPassword(req.password());
        ChatScheduleCreateReq scheduleReq = new ChatScheduleCreateReq(title, req.startAt(), req.place(), req.maxMembers(),
                true, req.placeId(), req.placeSessionToken(), req.placePin(), req.placeDetail(), req.meetingPoint());

        // Korea List 모집이면 그쪽 규칙을 트랜잭션의 첫 문장으로 보고, 일정을 만든 뒤 그 항목을 고른 사람들에게 알린다(API 24)
        AtomicReference<Long> scheduleId = new AtomicReference<>();
        Long roomId = groupChatService.createGroupChat(me, roomReq, image, imageFormat, PlaceLookup.NONE, PlaceLookup.NONE,
                itemId == null ? null : () -> koreaListPostService.requireCanPostAsMeetup(me, itemId, req.startAt()),
                (room, host) -> {
                    scheduleId.set(chatScheduleService.createScheduleInNewRoom(host, room.getId(), scheduleReq, place, meeting,
                            itemId).getId());
                    if (itemId != null) {
                        koreaListPostService.notifyPostedAsMeetup(host, itemId, room.getId(), scheduleId.get(), req.startAt());
                    }
                }).getRoomId();
        return new MeetupCreateRes(roomId, scheduleId.get());
    }
