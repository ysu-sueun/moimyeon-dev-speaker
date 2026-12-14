export type Session = { startsAt: string; endsAt: string };
export type Candidate = { id: number; label: string; status: string; sessions: Session[] };
export type CatalogItem = { id: number; title: string; category: string; region: string; price: number; status: string; host: string; candidates: Candidate[] };
export type Filters = { q: string; category: string; format: string; region: string; date: string; time: string; price: string; days: number[]; status: string; sort: string };
export const emptyFilters: Filters = { q:'', category:'',format:'',region:'',date:'',time:'',price:'',days:[],status:'',sort:'' };
export function matches(candidate: Candidate, f: Filters) {
  const sessions=candidate.sessions;
  if(!sessions.length) return !f.date && !f.days.length && !f.time && !f.format;
  if(f.format && (sessions.length===1?'원데이':'정규 과정')!==f.format) return false;
  if(f.date && sessions[0].startsAt.slice(0,10)<f.date) return false;
  return sessions.every(s=>{
    const day=new Date(s.startsAt.slice(0,10)+'T00:00:00Z').getUTCDay();
    const start=s.startsAt.slice(11,16),end=s.endsAt.slice(11,16);
    const range: Record<string,string[]>={morning:['06:00','12:00'],afternoon:['12:00','18:00'],evening:['18:00','24:00']};
    return (!f.days.length||f.days.includes(day)) && (!f.time || (s.startsAt.slice(0,10)===s.endsAt.slice(0,10)&&start>=range[f.time][0]&&end<=range[f.time][1]));
  });
}
// Closed or cancelled candidates can no longer be chosen, so cards and filters only use the rest.
export const selectable=(candidate:Candidate)=>candidate.status!=='CLOSED'&&candidate.status!=='CANCELLED';
// One-day/regular is decided from every candidate the host registered, before filtering.
export function formatOf(candidates:Candidate[]) {
 const counts=candidates.map(x=>x.sessions.length);
 return !counts.length?'일정 확인':counts.every(n=>n===1)?'원데이':counts.every(n=>n>1)?'정규 과정':'복합 일정';
}
export type SearchResult = CatalogItem & { format: string };
export function search(items:CatalogItem[],f:Filters): SearchResult[] {
 const query=f.q.trim().toLowerCase();
 return items.filter(c=>(!query||c.title.toLowerCase().includes(query))&&(!f.category||c.category===f.category)&&(!f.region||c.region===f.region)&&(!f.price||c.price<=Number(f.price))&&(!f.status||c.status===f.status)).map(c=>({...c,format:formatOf(c.candidates),candidates:c.candidates.filter(x=>selectable(x)&&matches(x,f))})).filter(c=>c.candidates.length||(!f.date&&!f.days.length&&!f.time&&!f.format)).sort((a,b)=>f.sort==='price'?a.price-b.price:f.sort==='date'?(a.candidates[0]?.sessions[0]?.startsAt??'~').localeCompare(b.candidates[0]?.sessions[0]?.startsAt??'~'):b.id-a.id);
}
export function image(category:string) { return ({드로잉:'drawing',향수:'perfume',목공:'wood',도자기:'pottery',반지:'ring',베이킹:'baking',선물:'flower',스포츠:'yoga'} as Record<string,string>)[category]??'pottery'; }
