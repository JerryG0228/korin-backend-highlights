// 발췌: WsNotificationDuplicateTargetTest.java 중 수신자 3명 발송 테스트만. 원 레포 67e33e09 기준 30~78줄. 나머지는 생략. 빌드용이 아니라 읽는 자료다.

/**
 * 메시지 하나에 수신자가 여럿이면 같은 (targetId, subTargetId) 로 알림 행이 여러 개 생긴다.
 * 예전에는 그 조합으로 단건 조회를 해서, 두 번째 수신자부터
 * {@code IncorrectResultSizeDataAccessException} 이 터지고 메시지 저장까지 롤백됐다.
 */
@SpringBootTest
@Transactional
@DisplayName("같은 target/subTarget 알림이 여러 개여도 인앱 발송이 깨지지 않는다")
class WsNotificationDuplicateTargetTest {

    private static final Long ROOM_ID = 4242L;
    private static final Long MESSAGE_ID = 777L;

    @Autowired private WsNotificationService wsNotificationService;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private MemberRepository memberRepository;

    @MockitoBean private SimpMessagingTemplate messagingTemplate;

    private List<Notification> notifications;

    @BeforeEach
    void setUp() {
        notifications = new ArrayList<>();
        // 수신자 3명이 같은 메시지에 대한 알림을 하나씩 갖는다 — 운영에서는 17명이었다
        for (int i = 0; i < 3; i++) {
            Member receiver = memberRepository.save(Member.builder()
                    .provider(AuthProvider.EMAIL)
                    .providerId("dup-receiver-" + i)
                    .email("dup-receiver-" + i + "@test.com")
                    .build());

            notifications.add(notificationRepository.save(new Notification(
                    999L, receiver.getId(), ROOM_ID, MESSAGE_ID,
                    COMMENT_NOTIFICATION, "title", "body", null
            )));
        }
    }

    @Test
    @DisplayName("수신자 3명 전원에게 예외 없이 발송된다")
    void deliversToEveryReceiverWithoutUniqueResultError() {
        assertThatCode(() -> notifications.forEach(wsNotificationService::sendNotificationToUser))
                .doesNotThrowAnyException();

        verify(messagingTemplate, times(3))
                .convertAndSendToUser(anyString(), eq(WsNotificationService.NOTIFICATION_QUEUE), any());
        assertThat(notifications).allSatisfy(n -> assertThat(n.getIsSent()).isTrue());
    }
