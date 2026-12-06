// 발췌: MeetupApiIntegrationTest.java 중 지도 범위 테스트 하나만. 원 레포 67e33e09 기준 895~921줄. 나머지는 생략. 빌드용이 아니라 읽는 자료다.

    @Test
    void 지도_범위는_모이는_곳만_안인_모임과_가는_곳만_안인_모임을_모두_돌려준다() throws Exception {
        Long room = groupRoom(host, "bbox", null);
        Instant start = NOW.plusSeconds(86400);
        Long placeIn = schedule(room, host, "place-in", start, null);
        Long meetingIn = schedule(room, host, "meeting-in", start, null);
        Long bothOut = schedule(room, host, "both-out", start, null);
        Long flashMeetingIn = flash(host, "flash-meeting-in", start, 10);
        // 서울(범위 안)과 안동(범위 밖)
        String set = "UPDATE chat_schedule SET place = 'p', place_lat = ?, place_lng = ?, meeting_label = 'm', meeting_lat = ?, "
                + "meeting_lng = ? WHERE id = ?";
        jdbcTemplate.update(set, 37.5571, 126.9236, 36.5684, 128.7294, placeIn);
        jdbcTemplate.update(set, 36.5684, 128.7294, 37.5571, 126.9236, meetingIn);
        jdbcTemplate.update(set, 36.5684, 128.7294, 36.5390, 128.5180, bothOut);
        jdbcTemplate.update("UPDATE group_chat_room SET meeting_label = 'm', meeting_lat = 37.6, meeting_lng = 127.0 WHERE room_id = ?",
                flashMeetingIn);

        List<String> inSeoul = ids(get("/meetups").param("swLat", "37.4").param("swLng", "126.8")
                .param("neLat", "37.7").param("neLng", "127.2"));

        assertThat(inSeoul).contains("SCHEDULE:" + placeIn, "SCHEDULE:" + meetingIn, "FLASH:" + flashMeetingIn)
                .doesNotContain("SCHEDULE:" + bothOut);
        List<String> inAndong = ids(get("/meetups").param("swLat", "36.4").param("swLng", "128.4")
                .param("neLat", "36.7").param("neLng", "128.9"));
        assertThat(inAndong).contains("SCHEDULE:" + placeIn, "SCHEDULE:" + meetingIn, "SCHEDULE:" + bothOut)
                .doesNotContain("FLASH:" + flashMeetingIn);
    }
