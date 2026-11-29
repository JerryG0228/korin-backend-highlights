// 발췌: MeetupQueryRepository.java 중 저장 목록 판정 SQL 과 이를 쓰는 메서드만 옮겼다(PR #495). 나머지는 생략.


    /**
     * 그 일정의 상세(4.1)가 회원(:memberId)에게 열린다. MeetupService.visibleScheduleRoom 과 같은 규칙이다. 방이 지워졌거나 1:1·학교 공지 방이면 닫혀 있다.
     * 비공개·어드민 숨김·시작함·취소면 방 활성 멤버, Kople 확정 예약자, 시작한 뒤 방을 나간 참석자(API 35.3)에게만 열린다.
     * 마지막 것은 attendedBeforeLeaving 이 쓰는 ATTENDED_FROM_HISTORY(+ ATTENDED_SCHEDULE)를 SQL 로 옮긴 것이다. 그쪽을 바꾸면 여기도 바꾼다.
     */
    private static String scheduleOpens(String id) {
        return """
                EXISTS (SELECT 1 FROM chat_schedule vs
                    JOIN group_chat_room vg ON vg.room_id = vs.room_id
                    JOIN chat_room vr ON vr.id = vg.room_id AND vr.deleted_at IS NULL
                    WHERE vs.id = %s AND vs.deleted_at IS NULL AND vg.university_id IS NULL
                    AND (vs.is_public = TRUE AND vs.admin_hidden_at IS NULL AND vs.start_at > :now AND vs.canceled_at IS NULL
                        OR EXISTS (SELECT 1 FROM chat_member vm1
                            WHERE vm1.room_id = vg.room_id AND vm1.member_id = :memberId AND vm1.left_at IS NULL)
                        OR EXISTS (SELECT 1 FROM kople_product vp JOIN kople_attendance va ON va.product_id = vp.id
                            WHERE vp.schedule_id = vs.id AND va.member_id = :memberId AND va.attending = TRUE)
                        OR vs.id IN (SELECT s.id FROM schedule_attendance_history h
                            JOIN chat_schedule s ON s.id = h.schedule_id AND s.deleted_at IS NULL
                            JOIN group_chat_room g ON g.room_id = s.room_id
                            JOIN chat_room gr ON gr.id = g.room_id AND gr.deleted_at IS NULL
                            WHERE h.member_id = :memberId AND s.is_public = TRUE
                            AND NOT EXISTS (SELECT 1 FROM kople_product kp WHERE kp.schedule_id = s.id)
                            AND NOT (EXISTS (SELECT 1 FROM chat_schedule_join j WHERE j.schedule_id = s.id AND j.member_id = :memberId)
                                AND EXISTS (SELECT 1 FROM chat_member cm
                                    WHERE cm.room_id = g.room_id AND cm.member_id = :memberId AND cm.left_at IS NULL))
                            AND s.start_at <= :now AND s.canceled_at IS NULL AND s.admin_hidden_at IS NULL AND s.korea_list_item_id IS NULL
                            AND g.university_id IS NULL AND g.category <> 'FLASH_MEETUP')))
                """.formatted(id);
    }

    /**
     * 그 번개의 상세가 회원에게 열린다. MeetupService.flashDetail 과 같은 규칙이다. 옛 Gathering 방(expires_at 없음)·학교 공지 방·
     * 지워진 방은 닫혀 있고, 어드민이 숨겼으면 방 활성 멤버에게만, 끝났으면(getFlashEndsAt 과 같은 COALESCE) 방 활성 멤버와
     * 참석했던 사람(API 35.1, :attendedFlashIds = findAttendedFlashIds)에게만 열린다.
     */
    private static String flashOpens(String id) {
        return """
                EXISTS (SELECT 1 FROM group_chat_room vf JOIN chat_room vfr ON vfr.id = vf.room_id AND vfr.deleted_at IS NULL
                    WHERE vf.room_id = %s AND vf.category = 'FLASH_MEETUP'
                    AND vf.expires_at IS NOT NULL AND vf.university_id IS NULL
                    AND (COALESCE(vf.meet_at, vf.expires_at) > :nowKst AND COALESCE(vf.curation_hidden, FALSE) = FALSE
                        OR EXISTS (SELECT 1 FROM chat_member vm2
                            WHERE vm2.room_id = vf.room_id AND vm2.member_id = :memberId AND vm2.left_at IS NULL)
                        OR vf.room_id IN (:attendedFlashIds)))
                """.formatted(id);
    }

    private static final String OPEN_BOOKMARK = """
            b.member_id = :memberId
            AND (b.target_type = 'SCHEDULE' AND %s
                OR b.target_type = 'FLASH' AND %s)
            """.formatted(scheduleOpens("b.target_id"), flashOpens("b.target_id"));

    /** 상세가 열리는 저장 행, 저장 최신순(id 내림차순)으로 before 보다 앞의 limit 개. */
    @SuppressWarnings("unchecked")
    public List<MeetupBookmark> findOpenBookmarks(Long memberId, long before, Instant now, int limit) {
        return opened(em.createNativeQuery("SELECT b.* FROM meetup_bookmark b WHERE " + OPEN_BOOKMARK
                        + " AND b.id < :before ORDER BY b.id DESC", MeetupBookmark.class), memberId, now)
                .setParameter("before", before)
                .setMaxResults(limit)
                .getResultList();
    }

    public long countOpenBookmarks(Long memberId, Instant now) {
        return ((Number) opened(em.createNativeQuery("SELECT COUNT(*) FROM meetup_bookmark b WHERE " + OPEN_BOOKMARK),
                memberId, now).getSingleResult()).longValue();
    }

    /** 저장 행 없이 그 모임 하나를 같은 조건으로 본다(저장하기 전 검사). Korea List 는 저장 대상이 아니라 false. */
    public boolean opensTo(Long memberId, MeetupType type, Long id, Instant now) {
        String sql = switch (type) {
            case SCHEDULE -> "SELECT COUNT(*) FROM chat_schedule t WHERE t.id = :id AND " + scheduleOpens("t.id");
            case FLASH -> "SELECT COUNT(*) FROM group_chat_room r WHERE r.room_id = :id AND " + flashOpens("r.room_id");
            case KOREA_LIST -> null;
        };
        return sql != null && ((Number) opened(em.createNativeQuery(sql), memberId, now)
                .setParameter("id", id).getSingleResult()).longValue() > 0;
    }

    /**
     * 일정 조건은 :now(UTC), 번개 조건은 :nowKst(meet_at 이 KST LocalDateTime) 를 쓴다. 같은 한 시각이다.
     * 번개 참석 판정(ChatMember.attended)은 UTC·KST 컬럼을 비교해야 해서 SQL 로 옮기지 않고 findAttendedFlashIds 의 id 를 넘긴다.
     */
