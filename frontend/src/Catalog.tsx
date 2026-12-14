import { useEffect,useRef,useState } from 'react';
import type { ReactNode,RefObject } from 'react';
import { api,errorMessage } from './api';
import { emptyFilters,image,search } from './catalogUtils';
import type { CatalogItem,Candidate,SearchResult } from './catalogUtils';
const days=['일','월','화','수','목','금','토'];
const money=(n:number)=>n.toLocaleString('ko-KR')+'원';
const states:Record<string,string>={RECRUITING:'모집 중',CONFIRMED:'개설 확정',CANCELLED:'모집 종료',COMPLETED:'종료'};
function Schedules({candidates,id}:{candidates:Candidate[];id:number}) {
 const track=useRef<HTMLDivElement>(null),drag=useRef<{x:number;left:number;moved:boolean}|null>(null),suppress=useRef(false);
 const move=(d:number)=>track.current?.scrollBy({left:d*track.current.clientWidth*.85,behavior:'smooth'});
 const endDrag=()=>{
  suppress.current=!!drag.current?.moved;
  drag.current=null;
  track.current?.classList.remove('is-dragging');
 };
 return <section className="catalog-list-schedules"><div className="list-schedules-head"><strong>수업 일정 <span>{candidates.length}개</span></strong><a href={`#/courses/${id}`}>전체 일정</a></div><div className="schedule-carousel">
 <div ref={track} className="schedule-track" tabIndex={0} role="region" aria-label="수업 후보 일정" onKeyDown={e=>{if(e.target===e.currentTarget&&['ArrowLeft','ArrowRight'].includes(e.key)){e.preventDefault();move(e.key==='ArrowLeft'?-1:1);}}}
 onPointerDown={e=>{
  suppress.current=false;
  const viewport=e.currentTarget;
  if(e.pointerType==='mouse'&&e.button===0&&viewport.scrollWidth>viewport.clientWidth){
   drag.current={x:e.clientX,left:viewport.scrollLeft,moved:false};
  }
 }}
 onPointerMove={e=>{
  const d=drag.current;
  if(!d||!(e.buttons&1))return;
  const dx=e.clientX-d.x;
  if(!d.moved&&Math.abs(dx)>7){
   d.moved=true;
   e.currentTarget.setPointerCapture(e.pointerId);
   e.currentTarget.classList.add('is-dragging');
  }
  if(d.moved){e.currentTarget.scrollLeft=d.left-dx;e.preventDefault();}
 }}
 onPointerUp={endDrag} onPointerCancel={endDrag}
 onLostPointerCapture={()=>{if(drag.current)endDrag();}}
 onPointerLeave={()=>{if(!drag.current?.moved)drag.current=null;}}
 onClickCapture={e=>{if(suppress.current&&e.detail>0){e.preventDefault();e.stopPropagation();suppress.current=false;}}}>
 {!candidates.length&&<p className="schedule-empty">지금 신청할 수 있는 일정이 없습니다.</p>}
 {candidates.map(c=>{const s=c.sessions[0];return <a className="schedule-preview" draggable={false} key={c.id} href={`#/courses/${id}`}><span className="schedule-label"><strong>{c.label}</strong><small>{c.sessions.length}회</small></span>{s&&<><span className="schedule-date">{s.startsAt.slice(0,10).replaceAll('-','.')} 시작</span><span className="schedule-time">{[...new Set(c.sessions.map(x=>days[new Date(x.startsAt.slice(0,10)+'T00:00:00Z').getUTCDay()]))].join('·')} {s.startsAt.slice(11,16)}–{s.endsAt.slice(11,16)}</span></>}</a>;})}</div>
 </div></section>;
}
function ScheduleDialog({course,dialog}:{course:SearchResult;dialog:RefObject<HTMLDialogElement|null>}) {
 return <dialog ref={dialog} className="catalog-schedule-dialog" aria-labelledby={`schedule-title-${course.id}`}>
  <header>
   <div><h2 id={`schedule-title-${course.id}`}>선택 가능한 일정</h2><p>{course.title}</p></div>
   <form method="dialog"><button type="submit" aria-label="일정 닫기">닫기</button></form>
  </header>
  {course.candidates.length===0 && <p>지금 신청할 수 있는 일정이 없습니다.</p>}
  {course.candidates.map(candidate=><section key={candidate.id}>
   <h3 className="schedule-label"><strong>{candidate.label}</strong><small>{candidate.sessions.length}회</small></h3>
   {candidate.sessions.length>0 && <ol>{candidate.sessions.map(session=>{
    const day=session.startsAt.slice(0,10);
    const endDay=session.endsAt.slice(0,10);
    const weekday=days[new Date(day+'T00:00:00Z').getUTCDay()];
    return <li key={session.startsAt}><time dateTime={session.startsAt}>{day.replaceAll('-','.')} ({weekday}) {session.startsAt.slice(11,16)}</time>
     {' – '}<time dateTime={session.endsAt}>{endDay!==day && endDay.replaceAll('-','.')+' '}{session.endsAt.slice(11,16)}</time></li>;
   })}</ol>}
  </section>)}
 </dialog>;
}

function Card({c,view}:{c:SearchResult;view:'grid'|'list'}) {
 const dialog=useRef<HTMLDialogElement>(null);
 return <article className="class-card catalog-card">
  <a className="catalog-card-link" href={`#/courses/${c.id}`} aria-labelledby={`catalog-title-${c.id}`}>
   <div className="catalog-thumbnail"><img src={`/assets/${image(c.category)}.jpg`} alt="" loading="lazy"/></div>
   <div className="catalog-card-badges">
    <span className="format-badge">{c.format}</span>
    <span className="catalog-status" data-status={c.status}>{states[c.status]??c.status}</span>
   </div>
   <div className="catalog-card-info">
    <div className="catalog-card-identity">
     <h3 id={`catalog-title-${c.id}`}>{c.title}</h3>
     <p className="catalog-card-host">{c.host}</p>
    </div>
    <div className="catalog-card-meta">
     <span className="catalog-category">{c.category}</span>
     <span className="catalog-region">{c.region}</span>
     <strong className="catalog-price">{money(c.price)}</strong>
    </div>
   </div>
  </a>
  {view==='list' ? <Schedules id={c.id} candidates={c.candidates}/> : <>
   <button type="button" className="catalog-schedule-trigger" aria-haspopup="dialog" onClick={()=>dialog.current?.showModal()}>
    선택 가능한 일정 {c.candidates.length}개 <span aria-hidden="true">›</span>
   </button>
   {c.candidates.length===0 && <p className="catalog-no-schedule">지금 신청할 수 있는 일정이 없습니다.</p>}
   <ScheduleDialog course={c} dialog={dialog}/>
  </>}
 </article>;
}
export function Catalog() {
 const [items,setItems]=useState<CatalogItem[]>([]),[f,setF]=useState({...emptyFilters}),[error,setError]=useState(''),[loading,setLoading]=useState(true),[more,setMore]=useState(true);
 const [view,setView]=useState<'grid'|'list'>(()=>localStorage.getItem('moimyeon-view-mode')==='list'?'list':'grid'),[collapsed,setCollapsed]=useState(false),[mobile,setMobile]=useState(false);
 const results=search(items,f);

 async function load(before?:number) {setLoading(true);setError('');try{const page=await api<CatalogItem[]>('/courses/catalog'+(before?'?before='+before:''));setItems(old=>before?[...old,...page]:page);setMore(page.length===20);}catch(e){setError(errorMessage(e));}finally{setLoading(false);}}
 useEffect(()=>{void load();},[]);
 const change=(key:string,value:string)=>setF(old=>({...old,[key]:value}));
 const group=(title:string,children:ReactNode)=><details className="filter-group"><summary>{title}</summary><div className="filter-group-content">{children}</div></details>;
 const select=(key:'region'|'time'|'price'|'status'|'sort',label:string,options:string[][])=><select aria-label={label} value={f[key]} onChange={e=>change(key,e.target.value)}>{options.map(([v,t])=><option key={v} value={v}>{t}</option>)}</select>;
 return <><section className="hero hero-b"><div className="editorial-label">MOIMYEON ATELIER <span>MAKE YOUR MOMENT</span></div><div className="editorial-grid"><div className="editorial-copy"><p className="eyebrow">일상에, 새로운 감각 하나</p><h1>취향을 발견하는<br/>가장 좋은 시간.</h1><p>마음에 드는 클래스를 찾고, 가능한 일정을 골라보세요.<br/>함께할 사람이 모이면 수업이 시작됩니다.</p><form id="search-form" onSubmit={e=>{e.preventDefault();document.getElementById('results')?.scrollIntoView();}}><label className="search-input"><input aria-label="클래스 검색" placeholder="클래스명 검색" value={f.q} onChange={e=>change('q',e.target.value)}/></label><button className="primary">클래스 찾기</button></form></div><div className="editorial-images"><figure><img src="/assets/perfume.jpg" alt="향수 만들기"/><figcaption>01 · 나를 닮은 향</figcaption></figure><figure><img src="/assets/drawing.jpg" alt="드로잉"/><figcaption>02 · 일상을 그리는 시간</figcaption></figure><span className="editorial-stamp">MAKE<br/>YOUR<br/>MOMENT</span></div></div></section>
 <section className="explore"><div className="browse-head"><div><p className="eyebrow">FIND YOUR NEXT MOMENT</p><h2>취향을 따라, 일정에 맞춰.</h2></div><button className="primary mobile-filter-trigger" onClick={()=>setMobile(!mobile)}>일정 필터</button></div>
 <aside className={`mvp-remote ${collapsed?'collapsed':''} ${mobile?'mobile-open':''}`} aria-label="검색 필터"><div className="remote-head"><strong>나에게 맞는 일정</strong><button className="remote-toggle" type="button" onClick={()=>setCollapsed(value=>!value)} aria-expanded={!collapsed} aria-controls="catalog-filter-body">{collapsed?'펼치기':'접기'}</button><button className="mobile-filter-trigger" onClick={()=>setMobile(false)}>닫기</button></div><div id="catalog-filter-body" className="remote-body" hidden={collapsed}>
 {group('지역',select('region','지역',[['','전체 지역'],...[...new Set(items.map(c=>c.region))].map(x=>[x,x])]))}
 {group('날짜',<label>이후 시작<input aria-label="이후 시작일" type="date" value={f.date} onChange={e=>change('date',e.target.value)}/></label>)}
 {group('시간',select('time','시간',[['','전체 시간'],['morning','오전 06–12'],['afternoon','오후 12–18'],['evening','저녁 18–24']]))}
 {group('가격',select('price','최대 가격',[['','전체 가격'],['60000','6만원 이하'],['100000','10만원 이하'],['200000','20만원 이하']]))}
 {group('요일',<div className="weekdays">{[1,2,3,4,5,6,0].map(d=><button key={d} aria-pressed={f.days.includes(d)} className={f.days.includes(d)?'active':''} onClick={()=>setF(old=>({...old,days:old.days.includes(d)?old.days.filter(x=>x!==d):[...old.days,d]}))}>{days[d]}</button>)}</div>)}
 {group('캘린더',<input type="date" aria-label="캘린더에서 시작일 선택" value={f.date} onChange={e=>change('date',e.target.value)}/>)}
 <p className="filter-help">정규 과정은 같은 후보의 모든 회차가 요일·시간 조건에 맞아야 합니다.</p><button className="secondary remote-reset" onClick={()=>setF({...emptyFilters,days:[]})}>조건 초기화</button></div></aside>
 <div className="format-tabs">{['','원데이','정규 과정'].map(x=><button key={x} className={f.format===x?'active':''} onClick={()=>change('format',x)}>{x||'전체 클래스'}</button>)}</div>
 <div className="topic-scroll">{['',...new Set(['드로잉','향수','목공','도자기','반지','베이킹','선물','스포츠',...items.map(c=>c.category).filter(category=>!['1','22'].includes(category.trim()))])].map((x,i)=><button key={x} className={f.category===x?'active':''} onClick={()=>change('category',x)}><span className="topic-art">{['✳','✎','◈','▥','◒','◎','◔','◡','✿'][i%9]}</span>{x||'전체'}</button>)}</div>
 <div id="results" className="results-toolbar"><p>클래스 <strong>{results.length}</strong>개</p><div>{select('status','모집 상태',[['','전체 상태'],['RECRUITING','모집 중'],['CONFIRMED','개설 확정'],['CANCELLED','모집 종료']])}{select('sort','정렬',[['','최신 등록'],['price','낮은 가격'],['date','빠른 시작일']])}<div className="view-switcher"><button type="button" className="view-toggle" aria-label={view==='grid'?'리스트 보기로 전환':'그리드 보기로 전환'} title={view==='grid'?'리스트 보기로 전환':'그리드 보기로 전환'} onClick={()=>{const next=view==='grid'?'list':'grid';setView(next);localStorage.setItem('moimyeon-view-mode',next);}}><svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" aria-hidden="true">{view==='grid'?<><rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><rect x="14" y="14" width="7" height="7" rx="1"/></>:<path d="M3 5h18M3 12h18M3 19h18"/>}</svg><span>{view==='grid'?'그리드':'리스트'}</span></button></div></div></div>
 {error&&<div role="alert">{error}<button onClick={()=>void load()}>다시 불러오기</button></div>}
 <div className={`class-grid view-${view}`}>{results.map(c=><Card key={c.id} c={c} view={view}/>)}</div>{!loading&&!error&&!results.length&&<div className="empty-state"><h3>조건에 맞는 클래스가 없습니다</h3><p>조건을 줄이거나 새 클래스를 등록해 주세요.</p></div>}{loading&&<p role="status">클래스를 불러오는 중…</p>}{more&&!loading&&!error&&<button className="primary" onClick={()=>void load(items.at(-1)?.id)}>클래스 더 불러오기</button>}<p className="catalog-scope">검색은 불러온 {items.length}개 클래스를 대상으로 합니다. 더 불러오면 같은 조건으로 함께 검색합니다.</p>
 </section></>;
}
