export class ApiError extends Error {
  constructor(public readonly status: number, public readonly detail?: string) {
    super(`HTTP ${status}`);
  }
}

export async function api<T>(path: string, body?: object | URLSearchParams): Promise<T> {
  const options: RequestInit = { cache: 'no-store', credentials: 'same-origin' };

  if (body !== undefined) {
    const csrf = await api<{ header: string; token: string }>('/auth/csrf');
    const isForm = body instanceof URLSearchParams;
    options.method = 'POST';
    options.headers = {
      [csrf.header]: csrf.token,
      'Content-Type': isForm ? 'application/x-www-form-urlencoded' : 'application/json',
    };
    options.body = isForm ? body : JSON.stringify(body);
  }

  const response = await fetch('/api' + path, options);
  if (!response.ok) {
    const problem = await response.json().catch(() => null);
    throw new ApiError(response.status, typeof problem?.message === 'string' ? problem.message : undefined);
  }
  return response.headers.get('content-type')?.includes('application/json')
    ? response.json()
    : undefined as T;
}

export function errorMessage(error: unknown): string {
  if (!(error instanceof ApiError)) return '서버에 연결할 수 없습니다.';
  if (error.detail) return error.detail;
  switch (error.status) {
    case 400: return '입력값을 확인해 주세요. 날짜는 한국 시각으로 입력합니다.';
    case 401: return '로그인 정보가 올바른지 확인해 주세요.';
    case 403: return '접근 권한이 없거나 세션이 만료되었습니다.';
    case 404: return '요청한 클래스를 찾을 수 없습니다.';
    case 409: return '현재 상태에서는 처리할 수 없습니다. 최신 상태를 확인해 주세요.';
    default: return '서버 또는 MySQL 연결을 확인해 주세요.';
  }
}
