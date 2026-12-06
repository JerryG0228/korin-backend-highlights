// 원본 67e33e09 · 575~623줄 발췌

    /**
     * 그룹방과 공개 일정을 함께 저장해 일정 생성에 실패하면 방도 롤백한다.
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

        // Korea List 모집 권한은 트랜잭션 시작 시 검사하고, 알림은 일정 ID가 생긴 뒤 보낸다.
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
