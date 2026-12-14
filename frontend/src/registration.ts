import type { ScheduleDraft } from './ScheduleEditor';
import type { Session } from './schedule';
export type RegistrationFields = {title:string;description:string;curriculum:string;included:string;notice:string;category:string;region:string;address:string;price:string;closes:string;maxOpen:string;method:string};
export type BandDraft={id:number;label:string;minimum:string;capacity:string;schedule:ScheduleDraft};
export const emptyRegistration:RegistrationFields={title:'',description:'',curriculum:'',included:'',notice:'',category:'도자기',region:'',address:'',price:'0',closes:'',maxOpen:'1',method:'LEXICOGRAPHIC'};
export const descriptionSections=['커리큘럼','포함 항목','준비물·유의사항'] as const;
export function composeDescription(f:RegistrationFields){return f.description.trim()+[['커리큘럼',f.curriculum],['포함 항목',f.included],['준비물·유의사항',f.notice]].filter(([,v])=>v.trim()).map(([k,v])=>'\n\n['+k+']\n'+v.trim()).join('');}
export function splitDescription(text:string){const result:Record<string,string>={소개:''};let key='소개';for(const line of text.split('\n')){const match=/^\[(커리큘럼|포함 항목|준비물·유의사항)\]$/.exec(line);if(match){key=match[1];result[key]??='';}else result[key]=(result[key]??'')+line+'\n';}for(const k in result)result[k]=result[k].trim();return result;}
export function registrationSignature(fields:RegistrationFields,bands:BandDraft[],oneDay:boolean){return JSON.stringify({fields,bands,oneDay});}
export function canPublish(current:string,reviewed:string|undefined){return !!reviewed&&current===reviewed;}
export function validateRegistration(f:RegistrationFields,bands:BandDraft[],now=Date.now()){
 const errors:string[]=[];
 for(const [key,label,max] of [['title','클래스명',100],['category','카테고리',30],['region','공개 지역',50],['address','상세 주소',255]] as const){if(!f[key].trim()||f[key].length>max)errors.push(`${label}을(를) ${max}자 이내로 입력해 주세요.`);}
 if(!f.description.trim()||composeDescription(f).length>5000)errors.push('소개를 입력하고 소개·커리큘럼·안내의 합계를 5,000자 이내로 줄여 주세요.');
 if(!f.price.trim()||!Number.isInteger(Number(f.price))||Number(f.price)<0||Number(f.price)>2147483647)errors.push('공통 수강료를 0 이상의 정수로 입력해 주세요.');
 const close=Date.parse(f.closes+'+09:00');if(!f.closes||!Number.isFinite(close)||close<=now)errors.push('모집 마감을 현재보다 미래인 한국 시각으로 지정해 주세요.');
 const max=Number(f.maxOpen);if(!Number.isInteger(max)||max<1||max>bands.length)errors.push('최대 개설 반 수를 후보 수 이하로 지정해 주세요.');
 if(!['LEXICOGRAPHIC','POINTS'].includes(f.method))errors.push('배정 비교 방식을 선택해 주세요.');
 if(!bands.length||bands.length>5)errors.push('수업 후보는 1~5개 등록할 수 있습니다.');
 bands.forEach((b,i)=>{if(!b.label.trim()||b.label.length>100)errors.push(`${i+1}번 후보 이름을 100자 이내로 입력해 주세요.`);const min=Number(b.minimum),cap=Number(b.capacity);if(!b.minimum.trim()||!b.capacity.trim()||!Number.isInteger(min)||!Number.isInteger(cap)||min<1||cap<min||cap>50)errors.push(`${i+1}번 후보는 1 ≤ 최소 인원 ≤ 정원 ≤ 50이어야 합니다.`);
 if(!b.schedule.accepted||b.schedule.dirty||!b.schedule.preview?.length)errors.push(`${i+1}번 후보 일정을 생성·확인하고 확정해 주세요.`);
 const sessions=b.schedule.preview??[];sessions.forEach((s:Session,n)=>{const start=Date.parse(s.startsAt+'+09:00'),end=Date.parse(s.endsAt+'+09:00');if(!Number.isFinite(start)||!Number.isFinite(end)||end<=start||start<=close||n>0&&start<Date.parse(sessions[n-1].endsAt+'+09:00'))errors.push(`${i+1}번 후보 ${n+1}회차의 시간·회차 중복·모집 마감을 확인해 주세요.`);});});return [...new Set(errors)];
}
