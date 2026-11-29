# chat-send: "메시지를 보냈는데 가끔 안 가요"

원 레포 PR #418(2026-09-30). 측정 도구는 `../load-test/`, 뒤이은 알림 아웃박스는 `../notification-outbox/`에 있습니다.

## 문제

재현 조건도 원인도 모르는 신고였습니다. 전송 구간에 타이머를 달고 k6 부하 시나리오로 재 보니 결함이 세 가지 나왔습니다.

## 원인

- 데드락. `chat_message` INSERT가 외래키 때문에 부모인 방 행에 공유 락을 걸고 곧이어 `updateCurrentMessage`가 같은 행에 배타 락을 요구합니다. 두 사람이 같은 방에 거의 동시에 보내면 서로의 공유 락 때문에 승격하지 못합니다. 방 인원과 상관없이 났고 개발 서버와 운영 DB의 데드락 기록에서 같은 패턴을 봤습니다.
- 연결 전체 종료. 권한 없는 방 구독이 거절되면 Spring 기본 동작이 ERROR 프레임을 보낸 뒤 연결을 닫습니다. STOMP는 연결 하나에 구독을 여러 개 얹으므로 정상 구독까지 죽습니다. 부하 테스트에서 10개 세션이 모두 끊겼고 거절 뒤 정상 방으로 보낸 전송은 0건 성공했습니다.
- 알림 예외가 메시지를 되돌림. 알림 조회가 한 행을 기대했는데 수신자 수만큼 행이 있어 예외가 났고 같은 트랜잭션의 메시지 저장까지 롤백됐습니다. 운영 로그(2026-09-09)에서 부하 테스트와 무관한 실사용자 건을 확인했습니다.

## 바꾼 것

- 방 행 락. `ChatService.java` 12~17줄에서 `send`가 방을 `findByIdForUpdate`로 읽습니다(`ChatRoomRepository.java` 19~24줄, `PESSIMISTIC_WRITE`). 처음부터 배타 락을 잡으니 승격이 없어집니다. 사용자 전송, 공지 봇, 시스템 메시지가 모두 `send`를 지나므로 락을 이 메서드 안에 뒀습니다. 바깥 계층에 두면 나머지 경로가 그대로 남습니다.
- 커밋 뒤 발송. `ChatFanoutListener.java`의 `broadcast`(76줄)와 `handleChatFanout`(95줄)이 둘 다 `AFTER_COMMIT`에 돕니다. 수신자 275명이면 약 7초 걸리던 알림 발송이 그동안 DB 락과 커넥션, STOMP 인바운드 스레드를 붙잡고 있었습니다. 브로드캐스트는 커밋 직후 같은 스레드에서 하고 알림은 `@Async` 전용 스레드풀에서 보냅니다. 방 행 락과 이 분리는 함께 나가야 했습니다. 락만 먼저 넣으면 발송 내내 방 전체가 막힙니다.
- 구독 거절. `WsStompErrorHandler.handleClientMessageProcessingError`(74줄)는 SUBSCRIBE 실패에 ERROR를 보내지 않습니다. 방 토픽이 아닌 목적지는 `toMessageFrame`이 거절된 구독의 id로 MESSAGE 프레임을 돌려주고 방 토픽은 그 구독으로 아무것도 보내지 않습니다. 멤버가 아니라 거절된 그룹방이면 `toRemovedFrame`(103줄)이 그 세션의 group-kick·group-delete 구독으로 알립니다. CONNECT 실패는 전처럼 연결을 끊습니다. PR 본문에는 모든 거절을 MESSAGE로 낮춘다고 적었는데 발췌한 코드는 그 뒤 방 토픽을 따로 다루게 바뀐 모습입니다.
- `DeadlockRetry.run`(24줄)은 교착에서 진 트랜잭션을 세 번까지 처음부터 다시 돌리는 유틸입니다. Spring 예외 종류가 아니라 원인 사슬의 `SQLException`(1213, SQLState 40001)으로만 판단합니다(`isDeadlockLoser`, 43줄).

## 확인한 방법

- `WsStompErrorHandlerTest`: `subscribeRejectionDoesNotCloseConnection`, `roomTopicRejectionSendsNothingOnThatSubscription`, `connectFailureStillClosesConnection`.
- `ChatFanoutListenerTest`: `broadcastIsSeparateFromDelivery`, `deliversWithoutRebroadcasting`, `deliveryFailureIsContained`. `DeadlockRetryTest`: `세_번까지만_돌리고_마지막_예외를_올린다`, `교착이_아닌_잠금_오류는_한_번만_돌린다`.
- 개발 서버에서 같은 조건으로 다시 쟀습니다. 데드락은 나지 않았습니다.

| 지표 | 개선 전 | 개선 후 |
|---|---|---|
| `reject_socket_closed` (거절 뒤 연결 종료) | 100% | 0% |
| `reject_send_after_reject` (거절 뒤 정상 방 전송) | 0% | 100% |
| `canary_echo_ms` p95 (한산한 방 왕복) | 2101ms | 1508ms |

PR의 신규 테스트는 옛 코드로 되돌려 운영과 같은 예외로 실패하는 것을 본 뒤 확정했습니다. 운영에 반영한 뒤 최근 7일(채팅 전송 51건)에는 같은 예외와 데드락이 한 건도 없었고 같은 증상의 재신고도 없었습니다.

## 한계

- 전후 수치는 개발 서버에서 잰 값입니다. 운영 로그는 7일치만 보관해 그 기간만 확인했습니다.
- 알림 조회를 없앤 수정과 데드락 회귀 테스트는 이 폴더에 옮기지 않았습니다. 방 행 락의 근거는 위 재측정과 운영 로그입니다.
- 구독 상태가 서버 프로세스 안에만 있는 simple broker라 서버 한 대를 전제로 합니다.
