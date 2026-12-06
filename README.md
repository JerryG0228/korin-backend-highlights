# KORIN 백엔드 개발 사례

KORIN은 한국에 온 유학생과 교환학생이 모임을 열고 찾는 앱입니다. 이 저장소에는 제가 Spring Boot 백엔드에서 맡은 작업 네 가지와 각 변경을 확인한 테스트를 모았습니다.

**기술 스택** · Java 17, Spring Boot 3, JPA(Hibernate 6.6), MySQL, WebSocket/STOMP

## 개발 사례

1~3번은 포트폴리오 PDF와 같은 순서입니다. 각 사례의 상세 문서에는 구현 과정, 검증 방법과 한계를 정리했습니다.

### 1. 모임 개설 시 시간과 장소를 한 번에 등록하기

예전에는 그룹 채팅방을 만든 뒤 일정을 따로 등록해야 해서 참가자들이 시간과 장소를 채팅으로 다시 물었습니다. 이제 모임을 열 때 시간과 장소를 받고, 방과 일정을 한 트랜잭션에 저장합니다. 일정 저장에 실패하면 방과 멤버, 생성 메시지도 함께 롤백됩니다.

[구현 과정](./meetup-create/README.md) · [일정 검증 실패 후 남은 데이터를 확인하는 테스트](https://github.com/JerryG0228/korin-backend-highlights/blob/c76b45f/meetup-create/src/test/java/maru/domain/chat/MeetupCreateAndQuotaApiTest.java#L43-L57)

### 2. 모이는 곳과 목적지 양쪽에서 모임 찾기

서울에서 모여 안동으로 가는 모임은 어느 쪽 지도에 보여야 할까요? 목적지만 저장하던 방식을 바꿔 모이는 곳도 따로 저장했습니다. 두 장소 중 한 곳만 지도 화면 안에 있어도 검색 결과에 나옵니다.

[지도 검색 기준을 정한 이유](./meetup-map/README.md) · [서울과 안동에서 각각 조회하는 테스트](https://github.com/JerryG0228/korin-backend-highlights/blob/c76b45f/meetup-map/src/test/java/maru/domain/chat/MeetupApiIntegrationTest.java#L4-L29)

### 3. 간헐적으로 채팅 메시지가 전달되지 않는 원인 찾기

같은 증상에 세 가지 원인이 있었습니다. 같은 방에 동시에 메시지를 보내면 데드락이 발생했고, 방 하나의 구독이 거절되면 연결 전체가 끊겼습니다. 알림 처리 중 발생한 예외가 메시지 저장까지 롤백하는 경우도 있었습니다. 전송 시 방의 쓰기 락을 먼저 잡고, 알림 발송을 커밋 뒤로 옮겼으며, 구독이 거절돼도 같은 연결의 다른 구독은 유지하도록 고쳤습니다.

[세 가지 원인과 수정 전후 측정 결과](./chat-send/README.md) · [전송 시 방의 쓰기 락을 잡는 코드](https://github.com/JerryG0228/korin-backend-highlights/blob/c76b45f/chat-send/src/main/java/maru/domain/chat/service/ChatService.java#L12-L17)

### 4. 첫 호출에서 힙을 소진한 쿼리 고치기

배포 후 Hibernate가 새 HQL 쿼리를 처음 해석하는 동안 힙이 가득 차 운영 API가 약 4시간 반 동안 응답하지 않았습니다. 문제가 된 쿼리를 네이티브 SQL로 옮기고, 캐시가 비어 있을 때 네 호출이 각각 100MB 미만을 할당하는지 회귀 테스트로 확인했습니다.

[장애 원인과 쿼리 변경 과정](./first-call-cost/README.md) · [첫 호출의 메모리 할당량을 재는 테스트](https://github.com/JerryG0228/korin-backend-highlights/blob/c76b45f/first-call-cost/src/test/java/maru/domain/chat/MeetupBookmarkQueryCostTest.java#L43-L62)

## 코드 발췌 범위

원본 저장소는 비공개입니다. 여기에는 제가 작성한 메서드와 테스트만 원래 패키지 경로에 발췌해 두어 독립적으로 빌드할 수 없습니다. 각 파일 첫 줄에서 원본 커밋과 줄 범위를 확인할 수 있습니다. 서버 주소와 토큰은 제외했습니다.
