import { useState } from 'react';
import { image } from './catalogUtils';
import { rankedStatus } from './ranked';
import './workspace.css';

export type Enrollment = {
 id:number; courseId:number; title:string; status:string; category:string; region:string; hostName:string;
 startsAt?:string|null; closesAt?:string|null; offerExpiresAt?:string|null; paymentDueAt?:string|null;
 decidedAt?:string|null; activityAt?:string|null; paymentState?:string|null;
};

type Event = { at:string; label:string };
type RequestGroup = 'reply'|'upcoming'|'other';
const formatDate = new Intl.DateTimeFormat('ko-KR',{timeZone:'Asia/Seoul',month:'long',day:'numeric',weekday:'short'});
const formatTime = new Intl.DateTimeFormat('ko-KR',{timeZone:'Asia/Seoul',hour:'2-digit',minute:'2-digit',hourCycle:'h23'});
const parseTime=(value:string)=>new Date(value+'+09:00');
export const shortDate=(value:string)=>formatDate.format(parseTime(value));
const time=(value:string)=>formatTime.format(parseTime(value));
export const won=(value:number)=>value.toLocaleString('ko-KR')+'원';

const requestFilters:{key:'all'|RequestGroup;label:string}[]=[
 {key:'all',label:'전체'},{key:'reply',label:'응답 필요'},{key:'upcoming',label:'수강 예정'},{key:'other',label:'대기·지난 내역'}
];
const legacyStatuses:Record<string,string>={PENDING:'신청 대기',CONFIRMED:'수강 확정',RELEASED:'신청 해제',CANCELLED:'취소',PAYMENT_FAILED:'결제 실패',COMPLETED:'수강 완료',NO_SHOW:'미참석'};
function requestEntry(entry:Enrollment,legacy:boolean,now:number){
 const upcoming=['REGISTERED','CONFIRMED'].includes(entry.status)&&!!entry.startsAt&&parseTime(entry.startsAt).getTime()>=now;
 const group:RequestGroup=entry.offerExpiresAt?'reply':upcoming?'upcoming':'other';
 let event:Event|undefined;
 if(entry.offerExpiresAt)event={at:entry.offerExpiresAt,label:'수강 제안 응답 기한'};
 else if(entry.status==='PAYMENT_PENDING'&&entry.paymentDueAt)event={at:entry.paymentDueAt,label:'모의 결제 기한'};
 else if(entry.startsAt&&['REGISTERED','CONFIRMED','CONDITIONAL','COMPLETED','NO_SHOW'].includes(entry.status))event={at:entry.startsAt,label:entry.status==='CONDITIONAL'?'후보 첫 수업':'첫 수업'};
 else if(entry.closesAt&&['SUBMITTED','WAITING'].includes(entry.status))event={at:entry.closesAt,label:'모집 마감'};
 else if(entry.activityAt)event={at:entry.activityAt,label:'신청 내역 기준일'};
 else if(entry.decidedAt)event={at:entry.decidedAt,label:'모집 판정'};
 const label=legacy?(legacyStatuses[entry.status]??entry.status):rankedStatus(entry.status);
 return {...entry,key:(legacy?'legacy-':'ranked-')+entry.id,group,event,label:group==='reply'?'응답 필요':group==='upcoming'?'수강 확정':label,
  action:group==='reply'?'수강 제안 확인':group==='upcoming'?'수업 정보 보기':'신청 상세'};
}

export function MyRequests({ranked,legacy}:{ranked:Enrollment[];legacy:Enrollment[]}){
 const [filter,setFilter]=useState<'all'|RequestGroup>('all');
 const now=Date.now();
 const entries=[
  ...ranked.map(entry=>requestEntry(entry,false,now)),
  ...legacy.map(entry=>requestEntry(entry,true,now))
 ].sort((a,b)=>{
  const left=a.event?parseTime(a.event.at).getTime():null,right=b.event?parseTime(b.event.at).getTime():null;
  if(left===null)return right===null?0:1;
  if(right===null)return -1;
  if((left>=now)!==(right>=now))return left>=now?-1:1;
  return left>=now?left-right:right-left;
 });
 const filtered=filter==='all'?entries:entries.filter(entry=>entry.group===filter);
 const next=entries.find(entry=>entry.group==='reply')??entries.find(entry=>entry.event&&parseTime(entry.event.at).getTime()>=now);
 return <div className="service-workspace">
  <div className="service-heading"><div><h1>내 신청</h1><p>응답 기한과 다가오는 수업을 확인하세요.</p></div></div>
  <div className={`request-layout${next?' has-next':''}`}>
   <section className="service-panel" aria-labelledby="request-list-title">
    <div className="service-panel-title"><h2 id="request-list-title">신청 내역</h2><span>{filtered.length}건</span></div>
    <div className="workspace-filters" role="group" aria-label="신청 상태 필터">{requestFilters.map(({key,label})=>
     <button type="button" key={key} aria-pressed={filter===key} onClick={()=>setFilter(key)}>{label} <small>{key==='all'?entries.length:entries.filter(entry=>entry.group===key).length}</small></button>
    )}</div>
    {filtered.length===0 ? <div className="workspace-empty"><p>{entries.length?'이 상태의 신청 내역이 없습니다.':'아직 신청한 클래스가 없습니다.'}</p>{!entries.length&&<a href="#/">클래스 둘러보기</a>}</div> :
     <ol className="request-timeline">{filtered.map(entry=><li className="request-event" key={entry.key}>
      <div className="request-date">{entry.event?<><time dateTime={entry.event.at+'+09:00'}>{shortDate(entry.event.at)}</time><span>{entry.event.label} · {time(entry.event.at)}</span></>:<span>일정 미정</span>}</div>
      <div className="request-record">
       <img src={`/assets/${image(entry.category)}.jpg`} alt="" loading="lazy"/>
       <div><span className={`workspace-badge ${entry.group}`}>{entry.label}</span><h3><a href={`#/courses/${entry.courseId}`}>{entry.title}</a></h3><p>{[entry.hostName,entry.region].filter(Boolean).join(' · ')}</p></div>
       <div className="request-links">{entry.paymentState&&<span>{rankedStatus(entry.paymentState)}</span>}<a className="workspace-link" href={`#/courses/${entry.courseId}`}>{entry.action}</a></div>
      </div>
     </li>)}</ol>}
   </section>
   {next?.event&&<aside className="service-panel next-request">
    <img src={`/assets/${image(next.category)}.jpg`} alt=""/>
    <div><p className="next-label">{next.group==='reply'?'응답이 필요한 제안':'다가오는 일정'}</p><h2>{next.title}</h2>
     <p>{next.event.label} · {shortDate(next.event.at)} {time(next.event.at)}</p>
     <a className="workspace-link primary-link" href={`#/courses/${next.courseId}`}>{next.action}</a>
    </div>
   </aside>}
  </div>
 </div>;
}

export type HostCourse = {id:number;title:string;region:string;price:number;status:string;category:string;closesAt:string|null;startsAt:string|null;participants:number};
export type HostCount = {status:string;count:number};
export const courseFilters=[
 {key:'',label:'전체'},{key:'RECRUITING',label:'모집 중'},{key:'CONFIRMED',label:'개설 확정'},{key:'CANCELLED',label:'모집 종료'},{key:'COMPLETED',label:'종료'}
];
const courseLabel=(status:string)=>courseFilters.find(filter=>filter.key===status)?.label??status;
export function HostMetrics({counts}:{counts:HostCount[]}){
 return <dl className="workspace-metrics">
  <div><dt>등록한 클래스</dt><dd>{counts.reduce((total,row)=>total+row.count,0)}개</dd></div>
  {courseFilters.slice(1).map(({key,label})=><div key={key}><dt>{label}</dt><dd>{counts.find(row=>row.status===key)?.count??0}개</dd></div>)}
 </dl>;
}
export function HostTable({courses}:{courses:HostCourse[]}){
 if(!courses.length)return <div className="workspace-empty"><p>표시할 클래스가 없습니다.</p></div>;
 return <div className="host-table-scroll"><table className="host-table">
  <caption className="workspace-visually-hidden">내가 등록한 클래스의 모집 및 수업 일정</caption>
  <thead><tr><th scope="col">클래스</th><th scope="col">상태</th><th scope="col">일정 · 한국 시각</th><th scope="col">신청 현황</th><th scope="col"><span className="workspace-visually-hidden">관리</span></th></tr></thead>
  <tbody>{courses.map(course=>{
   const event=course.status==='RECRUITING'?course.closesAt:course.startsAt;
   return <tr key={course.id}>
    <th scope="row"><a href={`#/host/courses/${course.id}`}>{course.title}</a><small>{[course.category,course.region,won(course.price)].filter(Boolean).join(' · ')}</small></th>
    <td><span className={`workspace-badge ${course.status.toLowerCase()}`}>{courseLabel(course.status)}</span></td>
    <td>{event?<><time dateTime={event+'+09:00'}>{shortDate(event)} · {time(event)}</time><small>{course.status==='RECRUITING'?'모집 마감':'첫 수업'}</small></>:'—'}</td>
    <td>{course.participants}명 {course.status==='CONFIRMED'?'등록':'신청'}</td>
    <td><a className="workspace-link" href={`#/host/courses/${course.id}`} aria-label={course.title+' 관리'}>관리</a></td>
   </tr>;
  })}</tbody>
 </table></div>;
}
