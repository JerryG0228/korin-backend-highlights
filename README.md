# korin-backend-highlights

한국에 온 유학생과 교환학생이 모임을 열고 찾는 앱 KORIN의 백엔드(Spring Boot)에서 제가 작성한 코드만 골라 옮긴 읽기용 자료입니다. 원 레포는 비공개이고, 이 레포는 빌드되지 않습니다. 파일은 원래 패키지 경로에 두고 해당 메서드와 테스트만 남겼습니다. 각 파일 첫 줄에 원 레포 커밋과 줄 범위를 적었습니다. 서버 주소와 토큰은 넣지 않았습니다.

| 순서 | 폴더 | 무엇을 바꿨나 | 먼저 볼 곳 |
|---|---|---|---|
| 1 | `meetup-create/` | 모임을 열 때 시간·장소를 한 번에 받고, 일정 저장이 실패하면 방도 남기지 않음 | [MeetupCreateAndQuotaApiTest 43~57줄](https://github.com/JerryG0228/korin-backend-highlights/blob/c76b45f/meetup-create/src/test/java/maru/domain/chat/MeetupCreateAndQuotaApiTest.java#L43-L57) |
| 2 | `meetup-map/` | 모이는 곳과 가는 곳 중 한 곳만 지도 화면 안에 있어도 모임을 찾음 (제품 판단 사례) | [MeetupApiIntegrationTest 4~29줄](https://github.com/JerryG0228/korin-backend-highlights/blob/c76b45f/meetup-map/src/test/java/maru/domain/chat/MeetupApiIntegrationTest.java#L4-L29) |
| 3 | `chat-send/` | "메시지가 가끔 안 가요": 동시 전송 데드락, 구독 거절 하나에 연결 전체 종료, 알림 예외로 메시지 롤백 | [ChatService 12~17줄](https://github.com/JerryG0228/korin-backend-highlights/blob/c76b45f/chat-send/src/main/java/maru/domain/chat/service/ChatService.java#L12-L17) |
| 4 | `first-call-cost/` | 운영 장애: 새 쿼리의 첫 해석에서 힙이 가득 차 API가 4시간 반 응답하지 않음 | [MeetupBookmarkQueryCostTest 43~62줄](https://github.com/JerryG0228/korin-backend-highlights/blob/c76b45f/first-call-cost/src/test/java/maru/domain/chat/MeetupBookmarkQueryCostTest.java#L43-L62) |

1~3은 포트폴리오 PDF의 사례 1~3과 같은 순서입니다. 폴더마다 README에 문제, 바꾼 것, 확인한 방법, 한계를 적었습니다.

스택: Java 17, Spring Boot 3, JPA(Hibernate 6.6), MySQL, WebSocket/STOMP.
