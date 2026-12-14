import { test } from 'node:test';
import assert from 'node:assert/strict';
import { emptyFilters,search,matches } from '../src/catalogUtils.ts';
const s=(date,start='10:00',end='11:00')=>({startsAt:date+'T'+start+':00',endsAt:date+'T'+end+':00'});
const candidate=(id,sessions)=>({id,label:'후보',status:'OPEN',sessions});
const regular=candidate(1,[s('2030-01-07'),s('2030-01-09')]);
const f=(change)=>({...emptyFilters,days:[],...change});
const item={id:1,title:'베이킹',category:'베이킹',region:'서울',price:10000,status:'RECRUITING',host:'스튜디오',candidates:[regular]};
test('regular requires every session weekday',()=>{assert.equal(matches(regular,f({days:[1]})),false);assert.equal(matches(regular,f({days:[1,3]})),true);});
test('cannot combine weekdays across candidates',()=>{const c={...item,candidates:[candidate(1,[s('2030-01-07'),s('2030-01-08')]),candidate(2,[s('2030-01-09'),s('2030-01-10')])]};assert.equal(search([c],f({days:[1,3]})).length,0);});
test('time checks end time and overnight',()=>{assert.equal(matches(candidate(1,[s('2030-01-07','11:00','13:00')]),f({time:'morning'})),false);assert.equal(matches(regular,f({time:'morning'})),true);});
test('format, price and date use actual data',()=>{assert.equal(search([item],f({format:'원데이'})).length,0);assert.equal(search([item],f({price:'5000'})).length,0);assert.equal(search([item],f({date:'2030-01-08'})).length,0);});
test('text search matches only class titles',()=>{
 const entry={...item,title:'Weekend 식빵 만들기'};
 assert.equal(search([entry],f({q:' weekend '})).length,1);
 for(const query of [entry.host,entry.region,entry.category]){
  assert.equal(search([entry],f({q:query})).length,0);
 }
});
test('all matching candidates retained',()=>{assert.equal(search([{...item,candidates:[regular,{...regular,id:2}]}],f({}))[0].candidates.length,2);});
test('closed or cancelled candidates are hidden but still decide the format',()=>{const c={...item,candidates:[{...candidate(1,[s('2030-01-07')]),status:'CLOSED'},{...candidate(2,[s('2030-01-08')]),status:'CONFIRMED'},{...candidate(3,[s('2030-01-09')]),status:'CANCELLED'}]};const [r]=search([c],f({}));assert.deepEqual(r.candidates.map(x=>x.id),[2]);assert.equal(r.format,'원데이');assert.equal(search([c],f({days:[1]})).length,0);const ended={...c,candidates:[{...regular,status:'CLOSED'}]};const [e]=search([ended],f({}));assert.equal(e.candidates.length,0);assert.equal(e.format,'정규 과정');});
