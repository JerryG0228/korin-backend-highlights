// 채팅 WS 부하 테스트 — Test B(스레드 고갈) / Test C(구독 거절 세션 단절)
//
//   k6 run -e WS=wss://<dev-host>/ws -e BIG_ROOM=1 -e SMALL_ROOM=2 \
//          -e REJECT_ROOM=3 k6/ws-chat.js
//
// 사전 준비: docs/load-test-plan.md 의 시딩 절차, k6/tokens.json
import { WebSocket } from 'k6/websockets';
import { Trend, Rate, Counter } from 'k6/metrics';
import { SharedArray } from 'k6/data';
import { connectFrame, subscribeFrame, sendFrame, commandOf } from './stomp.js';

// tokens.json 은 방별로 나뉜다. 방마다 university 가 달라 아무 토큰이나 쓸 수 없다
// (UniversityRoomAccessValidator 가 같은 학교 학생만 통과시킨다).
//   { "storm": [...], "canary": "...", "reject": [...] }
const tokens = new SharedArray('tokens', () => [JSON.parse(open(__ENV.TOKENS || './tokens.example.json'))]);
const T = () => tokens[0];

const canaryEcho = new Trend('canary_echo_ms');   // 한산한 방 메시지의 왕복 시간
const canaryLost = new Rate('canary_lost');       // 5초 안에 안 돌아온 비율
const stormSent = new Counter('storm_sent');
const rejectErrorFrame = new Rate('reject_error_frame');  // 구독 거절 시 ERROR 프레임 수신
const rejectSocketClosed = new Rate('reject_socket_closed'); // 거절 후 소켓까지 닫힘
const rejectSendAfterReject = new Rate('reject_send_after_reject'); // 거절 후에도 정상 방으로 전송 가능

const WS = __ENV.WS;
const BIG_ROOM = Number(__ENV.BIG_ROOM);
const SMALL_ROOM = Number(__ENV.SMALL_ROOM);
const REJECT_ROOM = Number(__ENV.REJECT_ROOM);
const STORM_SOCKETS = Number(__ENV.STORM_SOCKETS || 4);  // prod 인바운드 스레드 수와 동일
const RUN_MS = Number(__ENV.RUN_MS || 300000);
const ECHO_DEADLINE_MS = 5000;

export const options = {
  scenarios: {
    storm: {
      executor: 'per-vu-iterations', vus: 1, iterations: 1,
      maxDuration: __ENV.STORM_MAX || '7m', exec: 'storm',
    },
    subscribeReject: {
      executor: 'per-vu-iterations', vus: 10, iterations: 1,
      maxDuration: '2m', startTime: __ENV.REJECT_START || '8m', exec: 'subscribeReject',
    },
  },
  thresholds: {
    canary_lost: ['rate<0.001'],
    canary_echo_ms: ['p(95)<500', 'p(99)<2000'],
    // 거절이 연결을 끊으면 안 된다. ERROR 프레임 자체는 와도 되지만 소켓은 살아야 한다.
    reject_socket_closed: ['rate<0.01'],
    reject_send_after_reject: ['rate>0.99'],
  },
};

// ── Test B: 대형 방 폭풍 + 한산한 방 카나리아 ──────────────────────────────
// 대형 방 전송이 인바운드 스레드를 붙잡으면, 무관한 방의 카나리아 메시지가
// 늦어지거나 아예 안 돌아온다. 그게 스레드 고갈의 직접 증거다.
export function storm() {
  for (let i = 0; i < STORM_SOCKETS; i++) stormSocket(i);
  canarySocket();
}

function stormSocket(idx) {
  const ws = new WebSocket(WS);
  ws.addEventListener('open', () => {
    ws.send(connectFrame(T().storm[idx % T().storm.length]));
    ws.send(subscribeFrame(`storm-${idx}`, `/topic/chat/room/${BIG_ROOM}`));

    // 대형 방에 5초마다 1건. 전송 자체가 7초 걸린다면 이것만으로 스레드가 늘 차 있다.
    const timer = setInterval(() => {
      ws.send(sendFrame('/app/chat/send',
        { roomId: BIG_ROOM, content: `loadtest-storm-${idx}-${Date.now()}`, messageType: 'COMMON' }));
      stormSent.add(1);
    }, Number(__ENV.STORM_INTERVAL_MS || 5000));

    setTimeout(() => { clearInterval(timer); ws.close(); }, RUN_MS);
  });
}

function canarySocket() {
  const ws = new WebSocket(WS);
  const pending = {};

  ws.addEventListener('open', () => {
    ws.send(connectFrame(T().canary));
    ws.send(subscribeFrame('canary', `/topic/chat/room/${SMALL_ROOM}`));

    const timer = setInterval(() => {
      const id = `${Date.now()}`;
      pending[id] = Date.now();
      ws.send(sendFrame('/app/chat/send',
        { roomId: SMALL_ROOM, content: `loadtest-canary-${id}`, messageType: 'COMMON' }));

      // 마감 시각까지 에코가 안 오면 유실로 센다.
      setTimeout(() => {
        if (pending[id]) { canaryLost.add(true); delete pending[id]; }
      }, ECHO_DEADLINE_MS);
    }, 2000);

    setTimeout(() => { clearInterval(timer); ws.close(); }, RUN_MS);
  });

  ws.addEventListener('message', (e) => {
    const m = /loadtest-canary-(\d+)/.exec(e.data);
    if (m && pending[m[1]]) {
      canaryEcho.add(Date.now() - pending[m[1]]);
      canaryLost.add(false);
      delete pending[m[1]];
    }
  });
}

// ── Test C: 권한 없는 방 구독이 세션 전체를 끊는가 ─────────────────────────
// StompChatRoomSubscribeInterceptor 가 학교 방 접근을 거부하면 예외를 던진다.
// Spring 기본 동작은 ERROR 프레임 + 연결 종료라, 같은 연결의 정상 구독까지 죽는다.
export function subscribeReject() {
  const ws = new WebSocket(WS);
  let rejected = false;
  let closingByUs = false;

  ws.addEventListener('open', () => {
    ws.send(connectFrame(T().reject[(__VU - 1) % T().reject.length]));
    ws.send(subscribeFrame('ok', `/topic/chat/room/${SMALL_ROOM}`));   // 정상 구독
    ws.send(subscribeFrame('bad', `/topic/chat/room/${REJECT_ROOM}`)); // 권한 없는 방

    // 거절 이후에도 정상 구독이 살아 있는지 확인.
    // 이미 끊겼으면 send 가 InvalidStateError 로 던지므로 상태를 보고 건너뛴다 —
    // 끊겼다는 사실 자체는 rejectSocketClosed 로 이미 집계된다.
    setTimeout(() => {
      if (ws.readyState !== 1) { rejectSendAfterReject.add(false); return; }
      ws.send(sendFrame('/app/chat/send',
        { roomId: SMALL_ROOM, content: `loadtest-after-reject-${__VU}`, messageType: 'COMMON' }));
      rejectSendAfterReject.add(true);
    }, 2000);

    setTimeout(() => { closingByUs = true; ws.close(); }, 10000);
  });

  ws.addEventListener('message', (e) => {
    if (commandOf(e.data) === 'ERROR') { rejected = true; rejectErrorFrame.add(true); }
  });

  // 우리가 닫기 전에 서버가 먼저 닫았으면 = 거절이 세션을 죽였다는 뜻
  ws.addEventListener('close', () => rejectSocketClosed.add(!closingByUs && rejected));
}
