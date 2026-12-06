package maru.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.management.ThreadMXBean;
import jakarta.persistence.EntityManagerFactory;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import maru.domain.chat.enums.MeetupType;
import maru.domain.chat.repository.MeetupQueryRepository;
import maru.domain.chat.service.ChatContentMessenger;
import maru.domain.place.service.PlaceCoordinatesResolver;
import maru.global.s3.service.S3Uploader;
import maru.global.security.jwt.TokenService;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.grammars.hql.HqlParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;

/**
 * 저장 목록·개수·저장 가능 판정의 첫 호출이 메모리를 얼마나 쓰는가.
 * 같은 조건을 HQL 로 쓰면 HQL 파서가 처음 해석할 때 3.7GB 를 할당해, 힙 478MB 운영 서버가 OOM 으로 멈췄다(2026-11-20).
 * 다른 테스트가 이미 해석해 둔 캐시에 기대지 않도록 Hibernate 해석 캐시와 HQL 파서 DFA 를 비우고 잰다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("모임 저장 조회 비용")
class MeetupBookmarkQueryCostTest {

    private static final long MAX_FIRST_CALL_BYTES = 100L << 20;

    @MockBean private S3Uploader s3Uploader;
    @MockBean private TokenService tokenService;
    @MockBean private ChatContentMessenger messenger;
    @MockBean private PlaceCoordinatesResolver placeCoordinatesResolver;
    @Autowired private MeetupQueryRepository repository;
    @Autowired private EntityManagerFactory emf;

    @Test
    void 첫_호출도_수백_MB_를_할당하지_않는다() {
        emf.unwrap(SessionFactoryImplementor.class).getQueryEngine().getInterpretationCache().close();
        new HqlParser(null).getInterpreter().clearDFA();
        Instant now = Instant.now();
        // 같이 도는 작은 HQL(번개 참석 id)은 비운 DFA 를 다시 채우는 데만 수십 MB 를 써서 먼저 한 번 부른다
        repository.findAttendedFlashIds(-1L, now);

        assertThat(allocated(() -> repository.countOpenBookmarks(-1L, now))).isLessThan(MAX_FIRST_CALL_BYTES);
        assertThat(allocated(() -> repository.findOpenBookmarks(-1L, Long.MAX_VALUE, now, 21))).isLessThan(MAX_FIRST_CALL_BYTES);
        assertThat(allocated(() -> repository.opensTo(-1L, MeetupType.SCHEDULE, -1L, now))).isLessThan(MAX_FIRST_CALL_BYTES);
        assertThat(allocated(() -> repository.opensTo(-1L, MeetupType.FLASH, -1L, now))).isLessThan(MAX_FIRST_CALL_BYTES);
    }

    private static long allocated(Runnable call) {
        ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long before = bean.getThreadAllocatedBytes(Thread.currentThread().getId());
        call.run();
        return bean.getThreadAllocatedBytes(Thread.currentThread().getId()) - before;
    }
}
