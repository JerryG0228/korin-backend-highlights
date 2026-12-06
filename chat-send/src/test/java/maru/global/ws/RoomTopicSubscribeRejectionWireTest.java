// 발췌: RoomTopicSubscribeRejectionWireTest.java 중 실제 포트 STOMP 연결로 강퇴 멤버 구독 거절을 보는 테스트 하나만(connect, repliesToRoomSubscribe 도우미 생략). 원 레포 67e33e09 기준 59~117줄. 나머지는 생략. 빌드용이 아니라 읽는 자료다.

/**
 * 방 토픽 구독이 거절될 때 앱이 실제로 받는 프레임(API 25).
 * <p>
 * 거절의 답은 {@code WsStompErrorHandler} 가 세션에 바로 쓴다. 인터셉터만 부르는 테스트로는 볼 수 없어서
 * 실제 포트에 STOMP 클라이언트를 붙인다. 클라이언트는 3.0.0 앱처럼 연결 직후 group-kick·group-delete 를 구독한다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("방 토픽 구독 거절 — 실제 STOMP 연결이 받는 프레임")
class RoomTopicSubscribeRejectionWireTest {

    private static final String KICK_QUEUE = "/user/queue/group-kick";
    private static final String DELETE_QUEUE = "/user/queue/group-delete";
    private static final String ERROR_QUEUE = "/user/queue/errors";

    @MockBean private S3Uploader s3Uploader;
    @MockBean private ChatContentMessenger messenger;

    @LocalServerPort private int port;
    @Value("${auth.jwt.secret}") private String jwtSecret;
    @Autowired private GroupChatService groupChatService;
    @Autowired private DirectChatService directChatService;
    @Autowired private SimpMessagingTemplate messagingTemplate;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;

    private final List<Client> clients = new ArrayList<>();
    private CommittedChatFixtures fixtures;
    private Member host;
    private Member alice;
    private Member outsider;
    private Long roomId;

    @BeforeEach
    void setUp() {
        fixtures = new CommittedChatFixtures(memberRepository, profileRepository, jdbcTemplate, transactionManager);
        host = fixtures.member("wr-host");
        alice = fixtures.member("wr-alice");
        outsider = fixtures.member("wr-out");
        roomId = createRoom("wire room");
        groupChatService.joinGroupChat(alice, roomId, null);
    }

    @AfterEach
    void cleanUp() {
        clients.forEach(client -> client.session.disconnect());
        fixtures.cleanUp();
    }

    @Test
    void 강퇴된_멤버가_방_토픽을_구독하면_그_구독은_조용하고_group_kick_으로_알린다() throws Exception {
        groupChatService.kickMember(host, roomId, alice.getId());
        Client client = connect(alice);

        assertThat(repliesToRoomSubscribe(client, roomId, "CHAT_4000"))
                .containsExactly(KICK_QUEUE + " {\"roomId\":" + roomId + ",\"reason\":\"KICKED\"}");
        assertThat(client.session.isConnected()).as("거절 뒤에도 연결 유지").isTrue();
    }
