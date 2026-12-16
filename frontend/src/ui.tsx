// 여러 화면이 함께 쓰는 조회·폼 틀 (3b 전 main.tsx 에 있던 것을 7a에서 옮김).
import { useEffect, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { api, ApiError, errorMessage } from './api.ts';
import type { Conflict } from './api.ts';
import { span } from './instructor.ts';

// refresh 값이 바뀌면 화면을 유지한 채 다시 조회합니다. 재조회 실패 시 기존 데이터를 그대로 둡니다.
// fallback: 불러오는 중·오류 문구를 감쌀 틀(대화상자 머리말 등). 없으면 문구만 그린다.
export function Resource<T>({ path, refresh = 0, children, fallback = node => node }: {
  path: string; refresh?: number; children: (data: T) => ReactNode; fallback?: (node: ReactNode) => ReactNode;
}) {
  const [result, setResult] = useState<{ data: T; path: string } | { error: string }>();
  useEffect(() => {
    let active = true;
    api<T>(path).then(
      data => { if (active) setResult({ data, path }); },
      error => {
        if (active) setResult(previous => previous && 'data' in previous && previous.path === path ? previous : { error: errorMessage(error) });
      },
    );
    return () => { active = false; };
  }, [path, refresh]);
  if (!result) return fallback(<p role="status">불러오는 중…</p>);
  if ('error' in result) return fallback(<p role="alert" className="problem">{result.error}</p>);
  return children(result.data);
}

/** 서버 오류 문구와 409 conflicts 목록(어느 일정이 왜 안 되는지)을 함께 보여 준다. */
export function Problem({ error }: { error: unknown }) {
  if (!error) return null;
  const conflicts: Conflict[] = error instanceof ApiError ? error.conflicts : [];
  return <div role="alert" className="problem">
    <p>{errorMessage(error)}</p>
    {conflicts.length > 0 && <ul>{conflicts.map((c, i) => <li key={i}>
      {c.requestId && !c.startsAt ? <a href={`#/requests/${c.requestId}`}>응답을 기다리는 기존 요청 보기</a> : <>
        {c.rank ? `${c.rank}순위 ` : ''}{c.startsAt && c.endsAt ? span(c.startsAt, c.endsAt) : ''}{c.reason ? ` — ${c.reason}` : ''}</>}
    </li>)}</ul>}
  </div>;
}

export function Form({ children, action, label, className }: {
  children: ReactNode; action: (data: FormData) => Promise<void>; label: string; className?: string;
}) {
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      await action(new FormData(event.currentTarget));
    } catch (problem) {
      setError(problem);
    } finally {
      setBusy(false);
    }
  }

  return <form onSubmit={submit} className={className}>{children}
    <Problem error={error} />
    <button className="primary" disabled={busy}>{busy ? '처리 중…' : label}</button>
  </form>;
}

export function Field({ name, label, type = 'text', maxLength }: {
  name: string; label: string; type?: string; maxLength?: number;
}) {
  return <label>{label}<input name={name} type={type} required maxLength={maxLength} /></label>;
}
