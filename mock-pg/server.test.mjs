import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { randomUUID } from 'node:crypto';
import { createGateway } from './server.mjs';
async function fixture(t) {
  const dir=fs.mkdtempSync(path.join(os.tmpdir(),'moimyeon-pg-'));
  const file=path.join(dir,'data.json');
  const server=createGateway({file});await new Promise(r=>server.listen(0,'127.0.0.1',r));
  t.after(async()=>{await new Promise(r=>server.close(r));fs.rmSync(dir,{recursive:true,force:true});});
  const base='http://127.0.0.1:'+server.address().port;
  const call=(id,method='GET',body,auth=true)=>fetch(base+'/payments/'+id,{method,headers:{Authorization:auth?'Bearer local-demo-token':'wrong','Content-Type':'application/json','Idempotency-Key':(id.endsWith('/refund')?'refund-':'charge-')+id.replace('/refund','')},body:body===undefined?undefined:JSON.stringify(body)});
  return {call,file,server};
}
test('approval replay and payload mismatch',async t=>{const {call}=await fixture(t);const id=randomUUID();
  const body={amount:50000,scenario:'APPROVE'};
  assert.equal((await (await call(id,'PUT',body)).json()).state,'PAID');
  assert.equal((await (await call(id,'PUT',body)).json()).state,'PAID');
  assert.equal((await call(id,'PUT',{...body,amount:1})).status,409);
});
test('decline is durable and replayed',async t=>{const {call,file}=await fixture(t);const id=randomUUID();
  assert.equal((await(await call(id,'PUT',{amount:0,scenario:'DECLINE'})).json()).state,'DECLINED');
  assert.equal(JSON.parse(fs.readFileSync(file))[id].state,'DECLINED');assert.equal((await(await call(id)).json()).state,'DECLINED');
});
test('approval persisted before lost response; retry does not duplicate',async t=>{const {call,file}=await fixture(t);const id=randomUUID();
  const pending=call(id,'PUT',{amount:5,scenario:'TIMEOUT_AFTER_APPROVAL'});
  let result;for(let i=0;i<100;i++){result=await(await call(id)).json();if(result.state==='PAID')break;await new Promise(r=>setTimeout(r,10));}
  assert.equal(result.state,'PAID');await pending;assert.equal(JSON.parse(fs.readFileSync(file))[id].chargeAttempts,1);
});
test('refund failures are retried; refund replay is idempotent',async t=>{const {call}=await fixture(t);const id=randomUUID();
  await call(id,'PUT',{amount:5,scenario:'REFUND_ERROR'});
  for(let i=0;i<2;i++)assert.equal((await call(id+'/refund','POST',{amount:5})).status,503);
  for(let i=0;i<2;i++)assert.equal((await(await call(id+'/refund','POST',{amount:5})).json()).state,'REFUNDED');
});
test('auth and negative amount validation',async t=>{const {call}=await fixture(t);const id=randomUUID();
  assert.equal((await call(id,'GET',undefined,false)).status,401);
  assert.equal((await call(id,'PUT',{amount:-1,scenario:'APPROVE'})).status,400);
  assert.equal((await call(id)).status,404);
});
test('state survives a server reconstruction',async t=>{const {call,file}=await fixture(t);const id=randomUUID();await call(id,'PUT',{amount:5,scenario:'APPROVE'});
  const recovered=createGateway({file});await new Promise(r=>recovered.listen(0,'127.0.0.1',r));
  try{const r=await fetch('http://127.0.0.1:'+recovered.address().port+'/payments/'+id,{headers:{Authorization:'Bearer local-demo-token'}});assert.equal((await r.json()).state,'PAID');}
  finally{await new Promise(r=>recovered.close(r));}
});
