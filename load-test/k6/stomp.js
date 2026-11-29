// STOMP 1.2 프레임 최소 구현. k6에는 STOMP 클라이언트가 없어 프레임을 직접 만든다.
export const NULL = '\u0000';

export function frame(command, headers = {}, body = '') {
  const head = Object.entries(headers).map(([k, v]) => `${k}:${v}`).join('\n');
  return `${command}\n${head}\n\n${body}${NULL}`;
}

// heart-beat:0,0 — 서버는 30초 하트비트를 광고하지만(WebSocketConfig.setHeartbeatValue)
// k6가 '\n'을 주기적으로 보내지 않으므로 0,0으로 꺼야 한다.
// 켜두면 SimpleBroker가 세션을 끊고, 그게 '메시지 유실'로 잘못 집계된다.
export function connectFrame(token) {
  return frame('CONNECT', {
    'accept-version': '1.2',
    'heart-beat': '0,0',
    Authorization: `Bearer ${token}`,
  });
}

export function subscribeFrame(id, destination) {
  return frame('SUBSCRIBE', { id, destination });
}

export function sendFrame(destination, payload) {
  return frame('SEND', { destination, 'content-type': 'application/json' },
    JSON.stringify(payload));
}

export function commandOf(raw) {
  return String(raw).split('\n', 1)[0];
}
