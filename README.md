# korin-backend-highlights

한국에 온 유학생과 교환학생이 친구, 모임, 생활 정보를 찾는 앱 KORIN의 백엔드(Spring Boot)에서 제가 작성한 코드만 골라 옮긴 읽기용 자료입니다. 빌드되지 않습니다. 파일은 원래 경로에 그대로 두어 `maru.*` import가 남아 있고 긴 클래스는 해당 메서드만 남겼습니다. 원 레포는 비공개이고 커밋 이력은 가져오지 않았으며 서버 주소와 토큰은 뺐습니다. 폴더마다 README에 문제, 원인, 바꾼 것, 확인한 방법, 한계를 적었습니다.

| 폴더 | 보여 주는 문제 | 먼저 볼 파일 | 원 레포 PR |
|---|---|---|---|
| `chat-send/` | "메시지를 보냈는데 가끔 안 가요". 데드락, 구독 거절 하나에 연결 전체 종료, 알림 예외가 메시지 저장을 롤백 | `src/main/java/maru/domain/chat/service/ChatService.java` | 원 레포 PR #418 |
| `notification-outbox/` | 알림 발송을 커밋 뒤로 옮기자 서버가 죽으면 알림 기록이 남지 않는 구간이 생김 | `src/main/java/maru/domain/notification/service/NotificationRetryScheduler.java` | 원 레포 PR #419 |
| `load-test/` | 재현 조건도 원인도 모르는 신고를 잴 방법이 없었음 | `k6/ws-chat.js` | 원 레포 PR #417 |
| `first-call-cost/` | 새 엔드포인트의 첫 호출에서 힙이 가득 차 운영 API가 4시간 반 동안 응답하지 않음 | `src/test/java/maru/domain/chat/MeetupBookmarkQueryCostTest.java` | 원 레포 PR #495, #496 |
| `meetup-place/` | 모임 장소를 하나만 적을 수 있어 모이는 곳과 층, 출구를 장소 이름에 섞어 적음 | `src/main/java/maru/domain/place/dto/MeetingPoint.java` | 원 레포 PR #477, #506 |
| `deploy/` | 서버 한 대에서 끊지 않고 새 버전으로 바꾸기, 그리고 그 스크립트가 낸 36초 502 | `.deploy/deploy.sh` | 없음 |

`load-test/`, `chat-send/`, `notification-outbox/`는 한 사건이라 이 순서로 읽으면 됩니다. 나머지 폴더는 서로 독립입니다.

스택: Java 17, Spring Boot, JPA(Hibernate 6.6), MySQL, Redis, WebSocket/STOMP, AWS SQS, k6, Prometheus·Grafana·Alertmanager, Docker, nginx, GitHub Actions, ECR.
