# 모임을 열 때 시간과 장소를 한 번에 등록하기

직접 모임을 열어 보니 참가자들이 채팅에서 시간과 장소를 다시 물었습니다. 그룹 채팅방을 먼저 만들고 일정을 따로 등록해야 했기 때문입니다. 모임 개설 시점에 시간과 장소를 받도록 바꿨습니다.

## 방과 일정은 함께 저장하고, 이미지는 먼저 업로드합니다

`POST /meetups` 요청 하나로 방, 방장 멤버, 생성 메시지, 공개 일정을 같은 트랜잭션에 저장합니다. 방을 만든 뒤 일정 검증에서 실패하더라도 네 종류의 행이 함께 롤백됩니다. [방 생성 트랜잭션](./src/main/java/maru/domain/chat/service/GroupChatService.java#L12-L58)

커버 이미지는 S3 업로드를 기다리는 동안 DB 락을 잡지 않도록 먼저 올립니다. 방 생성에 실패하면 이미 업로드한 키로 S3에 삭제를 요청합니다. 이 삭제까지 실패하면 이미지가 버킷에 남고 경고 로그를 기록합니다. 남은 이미지를 정리하는 배치는 없습니다. [이미지 정리 코드](./src/main/java/maru/domain/chat/service/GroupChatService.java#L63-L72)

## 검증

- 모임을 한 번 생성하면 방에 참여하지 않은 사람도 상세 화면에서 시간과 장소를 보고 목록에서 모임을 찾을 수 있습니다. [생성 성공 테스트](./src/test/java/maru/domain/chat/MeetupCreateAndQuotaApiTest.java#L4-L38)
- 시작 시각이 이미 지난 모임으로 요청하면 DB에 네 종류의 행이 모두 0개이고, 실제 업로드에 사용한 키로 S3 삭제를 요청합니다. [롤백 테스트](./src/test/java/maru/domain/chat/MeetupCreateAndQuotaApiTest.java#L43-L57)
