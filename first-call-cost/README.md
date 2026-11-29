# first-call-cost: 첫 호출에서 힙이 가득 찬 쿼리

원 레포 PR #495(쿼리 수정), #496(재발 방지 설정). 둘 다 2026-11-21.

## 문제

2026-11-20 밤 배포 뒤 새 엔드포인트가 처음 불리자 힙 메모리(상한 478MB)가 가득 찼습니다. 프로세스가 죽지 않고 남아 컨테이너 자동 재시작이 걸리지 않았고, 22:30부터 다음 날 03:05까지 운영 API가 응답하지 않았습니다.

## 원인

데이터 양이 아니었습니다. EXISTS, OR, IN 서브쿼리가 중첩된 HQL을 Hibernate 6.6의 HQL 파서가 처음 해석하는 동안 3.7~3.9GB를 할당합니다. 이 쿼리만 해석하는 독립 JVM을 띄워 재현했고 힙 400MB에서는 실패, 600MB에서는 성공했습니다. 두 번째 호출부터는 캐시되어 0MB입니다. 통합 테스트가 통과해도 첫 호출의 비용은 따로 재야 한다는 것을 이 장애로 배웠습니다.

## 바꾼 것

- `MeetupQueryRepository.java`: 조건 조각 `scheduleOpens`(9줄), `flashOpens`(39줄)와 이를 묶은 `OPEN_BOOKMARK`(51줄)를 같은 조건 그대로 네이티브 SQL로 옮겼습니다. `findOpenBookmarks`(59줄), `countOpenBookmarks`(67줄), `opensTo`(73줄)가 `createNativeQuery`를 씁니다. 엔티티에 걸려 있던 삭제 필터(`deleted_at IS NULL`)는 SQL에 직접 넣었습니다.
- QueryDSL JPA로 옮기지 않은 이유는 그쪽도 JPQL을 만들어 Hibernate에 넘기므로 해석 단계가 남기 때문입니다. 네이티브 SQL은 컴파일할 때 검증이 없어, 전부가 아니라 장애를 재현한 쿼리만 옮겼습니다.
- `.deploy/Dockerfile` 10줄: `-XX:+ExitOnOutOfMemoryError`로 메모리가 부족하면 JVM이 종료돼 자동 재시작이 걸립니다. 힙 덤프도 남깁니다.
- `.deploy/log_setting_file/alert_rules.yml`의 `JvmHeapHigh`: old gen 사용률 85% 이상이 5분 이어지면 울립니다. 재시작 정책은 프로세스가 죽어야 동작하므로, 죽지 않고 멈춘 상태를 잡는 경고를 따로 뒀습니다.

## 확인한 방법

`MeetupBookmarkQueryCostTest`의 `첫_호출도_수백_MB_를_할당하지_않는다`(44줄)입니다. Hibernate 해석 캐시를 닫고 HQL 파서의 DFA를 비운 뒤(45~46줄) 스레드 할당량을 `getThreadAllocatedBytes`로 재서(57~62줄), 네 호출 각각이 100MB 미만인지 봅니다(`MAX_FIRST_CALL_BYTES`, 34줄). 옛 코드로 돌리면 4,223MB가 나와 실패합니다.

H2 전체 테스트가 통과했고, MySQL 8.0 컨테이너로 저장 관련 테스트 22개를 돌려 20개가 통과했습니다. 실패한 2개는 옛 코드에서도 똑같이 실패합니다.

## 한계

- 이 테스트가 보는 것은 이 네 호출뿐입니다. 다른 쿼리의 첫 호출 비용은 재지 않습니다. QueryDSL JPA로 옮겼을 때의 할당량도 재지 않았습니다.
- 네이티브 SQL은 MySQL 문법에 묶이고, 같은 규칙이 서비스 코드와 SQL 두 곳에 있어 한쪽을 바꾸면 다른 쪽도 바꿔야 합니다(`scheduleOpens` 주석).
- 독립 JVM 재현 스크립트는 레포에 없어 방법만 적었습니다. `opened`, `findAttendedFlashIds`와 경고 규칙 14개 중 나머지 13개는 옮기지 않았습니다.
- 바깥에서 API를 확인하는 경고는 22:31부터 울렸지만 경고 문구의 주소가 틀려 02:51에야 원인을 찾기 시작했습니다. 문구는 PR #496에서 고쳤습니다.
