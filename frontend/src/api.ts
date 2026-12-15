/** 409 본문의 conflicts 항목(서버가 어느 일정이 왜 안 되는지 알려 줌). 모양은 API마다 조금 다르다. */
export type Conflict = { startsAt?: string; endsAt?: string; reason?: string; rank?: number; slotId?: number; bookingId?: number; requestId?: number };

export class ApiError extends Error {
  constructor(public readonly status: number, public readonly detail?: string, public readonly conflicts: Conflict[] = []) {
    super(`HTTP ${status}`);
  }
}

type Method = 'GET' | 'POST' | 'PUT' | 'DELETE';

/** body 를 주면 기본은 POST. PUT·DELETE 는 method 로 고른다. 변경 요청에는 CSRF 헤더를 붙인다. */
export async function api<T>(path: string, body?: object | URLSearchParams, method?: Method): Promise<T> {
  const options: RequestInit = { cache: 'no-store', credentials: 'same-origin' };
  const verb: Method = method ?? (body !== undefined ? 'POST' : 'GET');

  if (verb !== 'GET') {
    const csrf = await api<{ header: string; token: string }>('/auth/csrf');
    const isForm = body instanceof URLSearchParams;
    options.method = verb;
    options.headers = { [csrf.header]: csrf.token };
    if (body !== undefined) {
      options.headers['Content-Type'] = isForm ? 'application/x-www-form-urlencoded' : 'application/json';
      options.body = isForm ? body : JSON.stringify(body);
    }
  }

  const response = await fetch('/api' + path, options);
  if (!response.ok) {
    const problem = await response.json().catch(() => null);
    throw new ApiError(response.status, typeof problem?.message === 'string' ? problem.message : undefined,
      Array.isArray(problem?.conflicts) ? problem.conflicts : []);
  }
  return response.headers.get('content-type')?.includes('application/json')
    ? response.json()
    : undefined as T;
}

export function errorMessage(error: unknown): string {
  // fetch 의 네트워크 실패는 TypeError. 화면 검증(instructor.ts)이 던진 Error 는 그 문구를 그대로 보여 준다.
  if (!(error instanceof ApiError)) return error instanceof Error && !(error instanceof TypeError) && error.message
    ? error.message : '서버에 연결할 수 없습니다.';
  if (error.detail) return error.detail;
  switch (error.status) {
    case 400: return '입력값을 확인해 주세요. 날짜는 한국 시각으로 입력합니다.';
    case 401: return '로그인 정보가 올바른지 확인해 주세요.';
    case 403: return '접근 권한이 없거나 세션이 만료되었습니다.';
    case 404: return '요청한 정보를 찾을 수 없습니다.';
    case 409: return '현재 상태에서는 처리할 수 없습니다. 최신 상태를 확인해 주세요.';
    default: return '서버 또는 MySQL 연결을 확인해 주세요.';
  }
}
