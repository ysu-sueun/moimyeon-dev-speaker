import { useEffect, useRef, useState } from 'react';
import { api, ApiError, errorMessage } from './api';

import type { Session } from './schedule';
type Candidate = { id: number; label: string; minimum: number; capacity: number; sessions: Session[] };
type Checkout = { id: string; state: string; amount: number; attempts: number; lastError: string | null };
type View = {
  closesAt: string; state: string; accepting: boolean; maxOpen: number; method: string;
  candidates: { candidate: Candidate; state: string; occupied: number | null; receiptPosition: number | null; refillClosesAt?: string; reserved?: number; decisionReason?: string; refillClosed?: boolean }[];
  application: { slot: number | null; state: string; allowMove: boolean; paymentDueAt?: string | null; receiveProposals?: boolean } | null;
  preferences: number[];
  history: { fromSlot: number | null; toSlot: number | null; at: string }[];
  paymentState: string | null;
  consentFlow?: boolean;
  autoConfirmSlotIds?: number[];
  withdrawnSlotIds?: number[];
  offers?: { id: number; target: number; expiresAt: string }[];
  recommendations?: number[];
  canJoinLate?: boolean;
};

const reasons: Record<string, string> = {
  HOST_CONFLICT: '강사의 기존 확정·잠정 수업과 일정이 겹쳐 개설 대상에서 제외됐습니다.',
  OFFER_WINDOW_ELAPSED: '판정 시점에 수강 제안에 필요한 시간이 남지 않아 제외됐습니다.',
  INSUFFICIENT_APPLICANTS: '결제 완료한 유효 신청자가 최소 인원에 미달했습니다.',
  NOT_SELECTED: '개설 한도·일정·중복 배정 제약과 배정 평가를 적용한 결과 다른 반 조합이 선택됐습니다.',
  MINIMUM_NOT_MET: '제안 수락 인원을 확보하지 못했거나 응답 기한이 종료돼 개설되지 않았습니다.',
};
const methods: Record<string, string> = {
  LEXICOGRAPHIC: '1지망 배정 인원부터 비교', POINTS: '지망별 점수 합 비교',
};
const states: Record<string, string> = {
  SUBMITTED: '접수 완료', WAITING: '예비 대기', UNPLACED: '미배정', PAYMENT_PENDING: '모의 결제 대기',
  REGISTERED: '등록 완료', CANCELLED: '취소', PAYMENT_FAILED: '결제 실패 또는 기한 만료',
  CONDITIONAL: '수락 완료 · 반 개설 대기', HELD: '선결제 보관 중', ALLOCATED: '배정에 연결된 선결제', OFFER_PENDING: '수락 응답 대기', PROPOSING: '추가 동의 확인 중',
  REFUND_PENDING: '환불 요청 · PG 확인 중', REFUND_REVIEW: '환불 재확인 필요', CHARGE_REVIEW: '결제 재확인 필요', UNKNOWN: '결제 결과 확인 중', APPLIED: '결제 및 신청 접수 완료', DECLINED: '결제 거절',
  PENDING: '요청 생성', PAID: '완료', FAILED: '실패', REFUNDED: '모의 환불 완료', VOID: '청구 취소',
};
export const rankedStatus = (state: string) => states[state] ?? state;
function date(value: string) {
  return new Intl.DateTimeFormat('ko-KR', {
    timeZone: 'Asia/Seoul', dateStyle: 'full', timeStyle: 'short',
  }).format(new Date(value + '+09:00'));
}

// 상단 클래스 정보(상태·상세 주소)에 영향을 주는 값만 모은 비교용 문자열
function statusSignature(view: View) {
  return JSON.stringify([view.state, view.application?.state, view.application?.slot, view.paymentState,
    view.candidates.map(c => c.state)]);
}

export function RankedPanel({ id, owner, loggedIn, onStatusChange, price = 0 }: {
  id: string; owner: boolean; loggedIn: boolean; onStatusChange?: () => void; price?: number;
}) {
  const [view, setView] = useState<View>();
  const lastSignature = useRef<string>(undefined);
  useEffect(() => {
    if (!view) return;
    const signature = statusSignature(view);
    // 첫 조회는 상단과 같은 시점의 데이터이므로 건너뛰고, 이후 변화가 있을 때만 알립니다.
    if (lastSignature.current !== undefined && lastSignature.current !== signature) onStatusChange?.();
    lastSignature.current = signature;
  }, [view, onStatusChange]);
  const [known, setKnown] = useState(false);
  const [selected, setSelected] = useState<number[]>([]);
  const [move, setMove] = useState(false);
  const [autoSlots, setAutoSlots] = useState<number[]>([]);
  const [receive, setReceive] = useState(false);
  const [prepay, setPrepay] = useState(false);
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);
  const path = '/courses/' + id + '/ranked';
  const [checkouts, setCheckouts] = useState<Checkout[]>([]);
  const [scenario, setScenario] = useState('APPROVE');
  const [step, setStep] = useState(0);
  const [requestKey, setRequestKey] = useState<string>();
  const pendingPayload = useRef<object | undefined>(undefined);
  const observedCheckout = useRef('');
  const latest = checkouts[0];
  const paying = checkouts.some(c => ['PENDING', 'UNKNOWN', 'PAID', 'REFUND_PENDING', 'CHARGE_REVIEW', 'REFUND_REVIEW'].includes(c.state));
  useEffect(() => {
    if (!loggedIn || owner) { setCheckouts([]); return; }
    let active = true;
    async function refresh() {
      try {
        const orders = await api<Checkout[]>(path + '/checkouts');
        if (!active) return;
        setCheckouts(orders);
        const signature = orders.map(c => c.id + ':' + c.state).join('|');
        const changed = signature !== observedCheckout.current;
        observedCheckout.current = signature;
        if (changed && orders.length) {
          const result = await api<View | undefined>(path);
          if (active) accept(result);
        } else if (orders.some(c => ['PENDING', 'UNKNOWN', 'PAID', 'REFUND_PENDING'].includes(c.state))) {
          const result = await api<View | undefined>(path);
          if (active) { setView(result); setKnown(true); }
        } else if (orders.length) {
          const result = await api<View | undefined>(path);
          if (active) { setView(result); setKnown(true); }
        }
      } catch { /* Existing error UI handles manual requests; a logout stops polling. */ }
    }
    void refresh();
    const timer = window.setInterval(() => void refresh(), 2500);
    return () => { active = false; window.clearInterval(timer); };
  }, [path, loggedIn, owner]);
  async function checkout() {
    setBusy(true); setMessage('');
    const key = requestKey ?? crypto.randomUUID();
    setRequestKey(key);
    try {
      const payload = pendingPayload.current ?? {
        idempotencyKey: key, scenario,
        request: { slotIds: selected, autoConfirmSlotIds: autoSlots.filter(slot => selected.includes(slot)),
          allowMove: move, receiveProposals: receive, mockPrepay: prepay },
      };
      pendingPayload.current = payload;
      const result = await api<Checkout>(path + '/checkout', payload);
      pendingPayload.current = undefined;
      setCheckouts(await api<Checkout[]>(path + '/checkouts'));
      setRequestKey(undefined);
      setMessage(result.state === 'APPLIED' ? '기존 선결제로 신청을 수정했습니다. 추가 청구는 없습니다.' : '모의 PG에 결제를 요청했습니다. 승인 후 신청이 접수됩니다.');
      accept(await api<View | undefined>(path));
    } catch (error) {
      if (error instanceof ApiError && error.status >= 400 && error.status < 500) {
        pendingPayload.current = undefined; setRequestKey(undefined);
      }
      setMessage(errorMessage(error));
    }
    finally { setBusy(false); }
  }


  function accept(result: View | undefined) {
    setView(result);
    setKnown(true);
    setSelected(result?.preferences ?? []);
    setAutoSlots(result?.autoConfirmSlotIds ?? []);
    setReceive(result?.application?.receiveProposals ?? false);
    setPrepay(false);
    setMove(result?.application?.allowMove ?? false);
  }
  useEffect(() => {
    let active = true;
    api<View | undefined>(path).then(
      result => { if (active) { accept(result); pendingPayload.current = undefined; setRequestKey(undefined); } },
      error => { if (active) setMessage(errorMessage(error)); },
    );
    return () => { active = false; };
  }, [path]);

  async function act(endpoint?: string, body: object = {}) {
    setBusy(true);
    setMessage('');
    try {
      if (endpoint) await api(endpoint, body);
      accept(await api<View | undefined>(path));
    } catch (error) {
      setMessage(errorMessage(error));
    } finally {
      setBusy(false);
    }
  }

  if (!view) return <>
    {message && <p role="alert">{message}</p>}
    {!known && !message && <p>모집 정보를 불러오는 중…</p>}
  </>;

  const labels = new Map(view.candidates.map(({ candidate }) => [candidate.id, candidate.label]));
  function reorder(index: number, direction: number) {
    const order = [...selected];
    [order[index], order[index + direction]] = [order[index + direction], order[index]];
    setSelected(order);
  }

  const guided = loggedIn && !owner && (view.accepting || !!(view.consentFlow && view.canJoinLate && !view.application?.slot && !view.offers?.length));
  return <section className="booking-panel">
    <div className="booking-heading"><small>CHOOSE YOUR MOMENT</small><h2>내 일정에 맞춰 신청하기</h2><strong>{price.toLocaleString('ko-KR')}원</strong><p>후보를 여러 개 골라도 공통 수강료는 한 번만 모의 결제합니다.</p></div><div className="booking-content">
    {guided && <nav className="booking-steps" aria-label="신청 단계">{['일정 선택','지망·동의','결제 확인'].map((label,i)=><button key={label} type="button" aria-current={step===i?'step':undefined} disabled={busy || i>0&&!selected.length} onClick={()=>setStep(i)}>{i+1}. {label}</button>)}</nav>}
    {requestKey && <p>요청 결과가 불확실하면 같은 내용으로 다시 누르거나 페이지를 새로고침해 거래 내역을 확인하세요.</p>}
    {latest && <aside aria-live="polite">
      <strong>모의 PG · {rankedStatus(latest.state)}</strong>
      <p>{latest.amount.toLocaleString()}원 · 실패 횟수 {latest.attempts}</p>
      {['PENDING', 'UNKNOWN', 'PAID'].includes(latest.state) && <p>결제 확인 중입니다. 승인 후 신청이 저장되며, 접수할 수 없으면 자동 환불합니다.</p>}
      {['CHARGE_REVIEW', 'REFUND_REVIEW'].includes(latest.state) && <button disabled={busy}
        onClick={() => void act('/checkouts/' + latest.id + '/retry')}>거래 조회 후 안전하게 재시도</button>}
    </aside>}
    <p>공통 마감 {date(view.closesAt)} · 최대 {view.maxOpen}개 반 · {methods[view.method]}</p>
    {view.consentFlow && <p>지망순위는 선호도입니다. 자동 수강 확정은 후보마다 따로 동의합니다.
      선결제와 환불은 시연용 모의 처리입니다.</p>}
    {view.state === 'PROPOSING' && <p role="status">잠정 선택된 반에서 추가 수락을 받고 있습니다.
      최소 동의 인원 충족 전까지 개설이 확정되지 않습니다.</p>}
    {(view.offers ?? []).map(offer => <div className="offer-card" key={offer.id}>
      <h3>{labels.get(offer.target)} 수강 제안</h3>
      <p>응답 마감 {date(offer.expiresAt)}. 수락 전까지 현재 배정은 유지됩니다.</p>
      <button disabled={busy} onClick={() => void act(path + '/respond', { offerId: offer.id, accept: true })}>수락</button>{' '}
      <button className="secondary" disabled={busy} onClick={() => {
        if (window.confirm('이 후보를 거절하면 같은 후보에 다시 신청할 수 없습니다. 거절할까요?')) {
          void act(path + '/respond', { offerId: offer.id, accept: false });
        }
      }}>거절</button>
    </div>)}
    {(view.recommendations ?? []).length > 0 && <aside>
      <h3>신청 가능한 빈자리</h3>
      <p>{view.recommendations?.map(slot => labels.get(slot)).join(', ')}에 잔여석이 있습니다.
        아래 전체 일정을 확인하고 직접 신청해 주세요.</p>
    </aside>}
    {!view.accepting && view.state === 'RECRUITING'  && <p>모집이 마감되었습니다. 배정 결과를 준비 중입니다.</p>}
    {view.state === 'CANCELLED' && <p>개설 가능한 배정이 없어 모집이 무산되었습니다.</p>}
    {view.application && <div>
      <p><strong>{rankedStatus(view.application.state)}</strong>
        {view.application.slot != null && ' · ' + labels.get(view.application.slot)}</p>
      {view.paymentState && <p>모의 결제 · {rankedStatus(view.paymentState)}</p>}
      {view.application.paymentDueAt && <p>결제 기한 · {date(view.application.paymentDueAt)}</p>}
      {view.history.length > 0 && <details><summary>내 자리 변경 이력</summary>
        <ul>{view.history.map((event, i) => <li key={i}>
          {date(event.at)} · {event.fromSlot == null ? '신규 배정' : labels.get(event.fromSlot)}
          {' → '}{event.toSlot == null ? '자리 해제' : labels.get(event.toSlot)}
        </li>)}</ul></details>}
    </div>}
    <ul className="cards booking-options" hidden={guided && step !== 0}>{view.candidates.map(({ candidate, state, occupied, receiptPosition, refillClosesAt, reserved, decisionReason, refillClosed }) => {
      const index = selected.indexOf(candidate.id);
      return <li key={candidate.id}>
        <strong>{candidate.label}</strong>
        <p>최소 {candidate.minimum}명 · 정원 {candidate.capacity}명 · 총 {candidate.sessions.length}회
          {state === 'CONFIRMED' && ` · 개설 · 자리 배정 ${occupied}명`}
          {state === 'CLOSED' && ' · 미개설'}
          {view.consentFlow && state === 'AWAITING_HOST' && ' · 잠정 개설 · 추가 수락 확인 중'}
          {view.consentFlow && !!reserved && ' · 수락 대기 자리 ' + reserved + '명'}</p>
        {receiptPosition != null && <p>내 접수 순서 {receiptPosition}번
          {receiptPosition > candidate.capacity && ' · 예비 접수'} · 최종 배정은 마감 후 결정</p>}
        {refillClosesAt && <p>충원 마감 {date(refillClosesAt)}{refillClosed && ' · 충원 종료'}</p>}
        {decisionReason && <p role="status">{reasons[decisionReason] ?? decisionReason}</p>}
        {view.withdrawnSlotIds?.includes(candidate.id) && <p>거절 또는 만료로 철회한 후보입니다.</p>}
        <details><summary>전체 회차 {candidate.sessions.length}개 확인</summary><ol>{candidate.sessions.map((session, i) => <li key={i}>
          {date(session.startsAt)} ~ {date(session.endsAt)}
        </li>)}</ol></details>
        {(view.accepting || view.consentFlow && view.canJoinLate && !view.application?.slot && !view.offers?.length)
          && loggedIn && !owner && <button type="button" className="secondary" disabled={busy || !!view.withdrawnSlotIds?.includes(candidate.id)
            || !view.accepting && (state !== 'CONFIRMED' || !refillClosesAt || Date.now() >= new Date(refillClosesAt + '+09:00').getTime() - 3600000)}
          onClick={() => setSelected(index >= 0
            ? selected.filter(value => value !== candidate.id) : [...selected, candidate.id])}>
          {index >= 0 ? `${index + 1}지망 선택 해제` : '지망 후보에 추가'}
        </button>}
      </li>;
    })}</ul>
    {(view.accepting || view.consentFlow && view.canJoinLate && !view.application?.slot && !view.offers?.length)
      && loggedIn && !owner && <>
      <div hidden={guided && step !== 1}><p>{view.consentFlow
        ? '배정 제안을 받고 싶은 반을 선택하세요. 자동 확정에 동의한 반은 별도 응답 없이 배정됩니다. 신청 시 공통 수강료를 모의 선결제합니다.'
        : '배정되면 수강할 수 있는 반만 선택하세요. 신청 시 결제되지 않습니다.'}</p>
      <ol>{selected.map((slot, index) => <li key={slot} className="row">
        <span>{index + 1}지망 · {labels.get(slot)}</span>
        <button disabled={busy || index === 0} onClick={() => reorder(index, -1)}>위로</button>
        <button disabled={busy || index === selected.length - 1} onClick={() => reorder(index, 1)}>아래로</button>
      </li>)}</ol>
      <label><span><input type="checkbox" checked={move} disabled={busy}
        onChange={event => setMove(event.target.checked)} /> 첫 수업 전 빈자리가 생기면 상위 지망으로 자동 이동</span></label>
      {view.consentFlow && <>
        {selected.map(slot => <label key={slot}><span><input type="checkbox"
          checked={autoSlots.includes(slot)} onChange={e => setAutoSlots(e.target.checked
            ? [...autoSlots, slot] : autoSlots.filter(id => id !== slot))} />
          {labels.get(slot)} 자동 수강 확정에 동의</span></label>)}
        <label><span><input type="checkbox" checked={receive} onChange={e => setReceive(e.target.checked)} />
          신청하지 않은 개설 반의 빈자리 제안 받기</span></label>
      </>}
      </div><div hidden={guided && step !== 2}>
      <div className="total-price"><span>전체 과정 · 1인</span><strong>{price.toLocaleString('ko-KR')}원</strong></div>
      <label>결제수단<select disabled><option>모의 PG</option></select></label>
      {view.consentFlow && <>
        <label><span><input type="checkbox" checked={prepay} onChange={e => setPrepay(e.target.checked)} />
          전체 일정을 확인했으며 공통 수강료 모의 선결제에 동의합니다.</span></label>
      </>}
      {view.consentFlow && <label>모의 PG 테스트 시나리오
        <select value={scenario} disabled={busy || paying || !!requestKey} onChange={e => setScenario(e.target.value)}>
          <option value="APPROVE">정상 승인</option><option value="DECLINE">승인 거절</option>
          <option value="SERVER_ERROR">서버 오류 후 재시도</option><option value="TIMEOUT_BEFORE_APPROVAL">승인 전 응답 지연</option>
          <option value="TIMEOUT_AFTER_APPROVAL">승인 후 응답 유실</option><option value="REFUND_ERROR">환불 오류 후 재시도</option>
          <option value="REFUND_TIMEOUT">환불 완료 후 응답 유실</option>
        </select>
      </label>}
      <button disabled={busy || paying || !selected.length || !!view.consentFlow && !prepay}
        onClick={() => view.consentFlow ? void checkout() : void act(path + '/apply', {
          slotIds: selected, autoConfirmSlotIds: autoSlots.filter(slot => selected.includes(slot)),
          allowMove: move, receiveProposals: receive, mockPrepay: prepay,
        })}>{view.consentFlow ? '모의 PG 결제하고 신청' : '지망 저장'}</button>
      </div>
      {guided && step < 2 && <button type="button" className="primary wide" disabled={busy || !selected.length} onClick={()=>setStep(step+1)}>다음 단계</button>}
    </>}
    {!loggedIn && view.accepting && <p><a href="#/login">로그인하고 신청하기</a></p>}
    {view.consentFlow && view.application && !view.accepting && !owner && <fieldset disabled={busy}>
      <legend>자동 확정 및 제안 설정</legend>
      {view.preferences.map(slot => <label key={slot}><span><input type="checkbox"
        checked={autoSlots.includes(slot)} onChange={e => setAutoSlots(e.target.checked
          ? [...autoSlots, slot] : autoSlots.filter(id => id !== slot))} />{labels.get(slot)} 자동 확정 동의</span></label>)}
      <label><span><input type="checkbox" checked={move} onChange={e => setMove(e.target.checked)} />
        상위 지망 이동 허용</span></label>
      <label><span><input type="checkbox" checked={receive} onChange={e => setReceive(e.target.checked)} />
        신청하지 않은 개설 반의 빈자리 제안 받기</span></label>
      <button type="button" onClick={() => void act(path + '/settings', {
        autoConfirmSlotIds: autoSlots.filter(slot => view.preferences.includes(slot)),
        allowMove: move, receiveProposals: receive,
      })}>설정 저장</button>
    </fieldset>}
    <div className="row">
      {view.application?.state === 'PAYMENT_PENDING' && <>
        <button disabled={busy} onClick={() => void act(path + '/pay', { success: true })}>모의 결제 성공</button>
        <button disabled={busy} onClick={() => void act(path + '/pay', { success: false })}>모의 결제 실패</button>
      </>}
      {view.application && (['WAITING', 'REGISTERED', 'PAYMENT_PENDING', 'OFFER_PENDING', 'CONDITIONAL'].includes(view.application.state)
        || view.accepting && view.application.state === 'SUBMITTED') &&
        <button className="secondary" disabled={busy} onClick={() => {
          if (window.confirm('이 클래스 신청을 취소하시겠습니까?')) void act(path + '/cancel');
        }}>신청·등록 취소</button>}
      {owner && !view.accepting && view.state === 'RECRUITING' &&
        <button disabled={busy} onClick={() => void act('/host' + path + '/decide')}>마감 배정 실행</button>}
      <button className="secondary" disabled={busy} onClick={() => void act()}>배정 결과 새로고침</button>
    </div>
    {message && <p role="alert">{message}</p>}
  </div></section>;
}

export { RankedCreate } from './RankedCreate';
