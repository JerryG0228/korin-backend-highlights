// 발췌: MeetupQueryRepository.java 중 일정 목록·지도 조회 findSchedules 만. 원 레포 67e33e09 기준 77~101줄. 나머지는 생략. 빌드용이 아니라 읽는 자료다.

    public List<Object[]> findSchedules(Filter filter, boolean full, After after, int limit) {
        String fullCondition = full
                ? " s.capacity IS NOT NULL AND " + SCHEDULE_JOIN_COUNT + " >= s.capacity"
                : " (s.capacity IS NULL OR " + SCHEDULE_JOIN_COUNT + " < s.capacity)";
        TypedQuery<Object[]> query = em.createQuery("SELECT s, g FROM ChatSchedule s, GroupChatRoom g WHERE "
                        + LISTED_SCHEDULE + """
                        AND s.startAt >= :from AND s.startAt < :to
                        AND (:category IS NULL OR g.category = :category)
                        AND (:university IS NULL OR EXISTS (
                            SELECT p.id FROM Profile p WHERE p.member.id = g.hostMemberId AND p.university = :university))
                        AND (:bbox = false OR (s.placeLat BETWEEN :swLat AND :neLat AND s.placeLng BETWEEN :swLng AND :neLng)
                            OR (s.meetingLat BETWEEN :swLat AND :neLat AND s.meetingLng BETWEEN :swLng AND :neLng))
                        AND (s.startAt > :cs OR (s.startAt = :cs AND (:incl = true OR (:tie = true AND s.id > :ci))))
                        AND """ + fullCondition + """

                        ORDER BY s.startAt ASC, s.id ASC
                        """, Object[].class)
                .setParameter("now", filter.now())
                .setParameter("from", filter.from())
                .setParameter("to", filter.to())
                .setParameter("category", filter.category())
                .setParameter("university", filter.university())
                .setParameter("cs", after.at());
        return bind(query, filter.bbox(), after).setMaxResults(limit).getResultList();
    }
