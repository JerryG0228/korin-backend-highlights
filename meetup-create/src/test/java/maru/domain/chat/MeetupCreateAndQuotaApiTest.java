// 발췌: MeetupCreateAndQuotaApiTest.java 중 성공 경로와 실패 롤백 테스트만. 원 레포 67e33e09 기준 108~143, 164~179줄. 나머지는 생략. 빌드용이 아니라 읽는 자료다.

    @Test
    void 모임_만들기는_방과_공개_일정과_참석을_한_번에_만든다() throws Exception {
        JsonNode created = data(mockMvc.perform(auth(multipart("/meetups")
                .file(json("meetupInfo", meetupInfo("picnic", "HOBBY_INTEREST", 10, "2031-01-01T05:00:00Z", "Hangang")))
                .file(new MockMultipartFile("image", "cover.jpg", "image/jpeg", JPEG)), host)));
        Long roomId = created.get("roomId").asLong();
        Long scheduleId = created.get("scheduleId").asLong();
        fixtures.trackRoom(roomId);

        mockMvc.perform(auth(get("/chat/rooms/group/" + roomId), host))
                .andExpect(jsonPath("$.data.title").value("picnic"))
                .andExpect(jsonPath("$.data.category").value("HOBBY_INTEREST"))
                .andExpect(jsonPath("$.data.description").value("bring a mat"))
                .andExpect(jsonPath("$.data.maxMembers").value(10))
                .andExpect(jsonPath("$.data.memberCount").value(1))
                .andExpect(jsonPath("$.data.hostMemberId").value(host.getId()))
                .andExpect(jsonPath("$.data.hasPassword").value(false))
                .andExpect(jsonPath("$.data.myRole").value("OWNER"));
        // 공개 일정이라 방 멤버가 아닌 사람도 상세와 목록에서 본다
        mockMvc.perform(auth(get("/meetups/SCHEDULE/" + scheduleId), viewer))
                .andExpect(jsonPath("$.data.title").value("picnic"))
                .andExpect(jsonPath("$.data.category").value("HOBBY_INTEREST"))
                .andExpect(jsonPath("$.data.startAt").value("2031-01-01T05:00:00Z"))
                .andExpect(jsonPath("$.data.place.name").value("Hangang"))
                .andExpect(jsonPath("$.data.capacity").value(10))
                .andExpect(jsonPath("$.data.joinedCount").value(1))
                .andExpect(jsonPath("$.data.locked").value(false))
                .andExpect(jsonPath("$.data.room.roomId").value(roomId))
                .andExpect(jsonPath("$.data.writer.memberId").value(host.getId()))
                .andExpect(jsonPath("$.data.participants.preview[0].memberId").value(host.getId()))
                .andExpect(jsonPath("$.data.coverImageUrl").isNotEmpty());
        mockMvc.perform(auth(get("/meetups/SCHEDULE/" + scheduleId), host))
                .andExpect(jsonPath("$.data.joined").value(true))
                .andExpect(jsonPath("$.data.roomJoined").value(true));
        mockMvc.perform(auth(get("/meetups"), viewer).param("type", "SCHEDULE").param("size", "50"))
                .andExpect(jsonPath("$.data.items[?(@.id == " + scheduleId + ")].title").value("picnic"));

    // ... (생략)

    @Test
    void 모임_만들기는_일정이_실패하면_방도_만들지_않고_올린_커버를_지운다() throws Exception {
        // 지난 시작 시각은 방 INSERT 뒤의 일정 검증에서 걸린다
        mockMvc.perform(auth(multipart("/meetups")
                        .file(json("meetupInfo", meetupInfo("rollback", "HOBBY_INTEREST", 10, "2020-01-01T00:00:00Z", "Hangang")))
                        .file(new MockMultipartFile("image", "cover.jpg", "image/jpeg", JPEG)), host))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SCHEDULE_4006"));

        assertThat(count("SELECT COUNT(*) FROM group_chat_room WHERE host_member_id = ?", host.getId())).isZero();
        assertThat(count("SELECT COUNT(*) FROM chat_member WHERE member_id = ?", host.getId())).isZero();
        assertThat(count("SELECT COUNT(*) FROM chat_message WHERE sender_id = ?", host.getId())).isZero();
        assertThat(count("SELECT COUNT(*) FROM chat_schedule WHERE member_id = ?", host.getId())).isZero();
        ArgumentCaptor<String> uploaded = ArgumentCaptor.forClass(String.class);
        verify(s3Uploader).uploadImage(uploaded.capture(), any(), eq(ImageFileFormat.JPEG));
        verify(s3Uploader).deleteFile(uploaded.getValue());
    }
