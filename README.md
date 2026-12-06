# KORIN 백엔드 개발 사례

KORIN은 한국에 온 유학생과 교환학생이 모임을 열고 찾는 앱입니다. 비공개 원본에서 제가 맡은 Spring Boot 백엔드 구현과 테스트를 발췌했습니다. 이 저장소만으로는 빌드할 수 없습니다.

## 1. 모임을 열 때 시간과 장소를 한 번에 등록하기

예전에는 채팅방을 연 뒤 일정을 따로 등록해야 해서 참가자들이 시간과 장소를 채팅으로 다시 물었습니다. 모임 개설 요청 한 번으로 방과 일정을 함께 저장하고, 일정 등록에 실패하면 방도 함께 롤백하도록 바꿨습니다.

[모임 개설 과정](./meetup-create/README.md) · [일정 등록 실패 시 롤백 테스트](./meetup-create/src/test/java/maru/domain/chat/MeetupCreateAndQuotaApiTest.java#L43-L57)

## 2. 모이는 곳과 목적지 양쪽에서 모임 찾기

서울에서 모여 안동으로 가는 모임은 목적지만 기록하면 서울 지도에서 찾을 수 없습니다. 두 장소를 따로 저장하고, 어느 한 곳이라도 지도 화면 안에 있으면 검색 결과에 모임을 표시했습니다.

[지도 검색 기준을 정한 이유](./meetup-map/README.md) · [서울·안동 지도 검색 테스트](./meetup-map/src/test/java/maru/domain/chat/MeetupApiIntegrationTest.java#L20-L29)

## 3. 간헐적으로 채팅이 전달되지 않는 원인 찾기

“메시지가 가끔 안 가요”라는 신고를 조사해 세 가지 원인을 찾았습니다. 그중 방 하나의 구독 거절이 같은 연결의 다른 구독까지 끊던 문제를 고친 뒤, 개발 서버에서 같은 조건으로 측정한 구독 거절 후 연결 종료율이 100%에서 0%로 줄었습니다.

[세 가지 원인과 수정 전후 측정 결과](./chat-send/README.md) · [구독 거절 후 연결 유지 테스트](./chat-send/src/test/java/maru/global/ws/RoomTopicSubscribeRejectionWireTest.java#L54-L61)

## 4. 첫 호출에서 힙을 소진한 쿼리 고치기

Hibernate가 새 HQL 쿼리를 처음 해석하다 힙이 가득 차 운영 API가 약 4시간 반 동안 응답하지 않았습니다. 문제가 된 쿼리를 네이티브 SQL로 옮기고, 각 쿼리 경로를 처음 실행할 때 할당하는 메모리가 100MB 미만인지 확인하는 회귀 테스트를 추가했습니다.

[장애 원인과 쿼리 변경 과정](./first-call-cost/README.md) · [첫 호출 메모리 할당량 테스트](./first-call-cost/src/test/java/maru/domain/chat/MeetupBookmarkQueryCostTest.java#L43-L62)
