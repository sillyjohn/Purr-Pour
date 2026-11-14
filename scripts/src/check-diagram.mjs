/**
 * Black-box development checks. Creates only visitor-owned practice/demo orders;
 * never changes menu items, paid orders, roles or other visitors' data.
 * Usage: node scripts/src/check-diagram.mjs [http://localhost:80]
 */
import assert from "node:assert/strict";
import {randomUUID} from "node:crypto";

const base=process.argv[2]||"http://localhost:80";
let checks=0;
const check=(condition,message)=>{assert.ok(condition,message);checks++;};
const makeVisitor=()=>{
  let cookie="";
  return async(path,method="GET",body)=>{
    const res=await fetch(base+"/api"+path,{method,headers:{...(cookie?{cookie}:{}),...(body?{"content-type":"application/json"}:{})},
      ...(body?{body:JSON.stringify(body)}:{})});
    const set=res.headers.get("set-cookie");
    if(set?.includes("coffee_guest=")) cookie=set.split(";")[0];
    const data=await res.json();
    return {status:res.status,data,cookie};
  };
};
const visit=makeVisitor(),stranger=makeVisitor();
const {data:menu}=await visit("/menu");
const item=menu.items.find(m=>m.available);
assert.ok(item,"An available menu item is needed");
const input=quantity=>({menuItemId:item.id,quantity,catalogRevision:menu.revision,requestId:randomUUID()});
const firstInput=input(1);
const first=await visit("/diagram/runs","POST",firstInput);
check(first.status===202,"Run accepted");
const id=first.data.id;
const again=await visit("/diagram/runs","POST",firstInput);
check(again.data.id===id,"Network retry reuses same run");
check((await visit("/diagram/runs","POST",{...firstInput,quantity:2})).status===409,"Changed payload cannot reuse request ID");
check((await stranger("/diagram/runs/"+id)).status===404,"Other guest cannot read a run");
check((await stranger("/diagram/runs/"+id+"/received","POST")).status===404,"Other guest cannot acknowledge a run");
const second=await visit("/diagram/runs","POST",input(2));
const invalid=await visit("/diagram/runs","POST",input(0));
const normal=await visit("/orders","POST",{
  customerName:"Diagram regression",email:"diagram-check@example.invalid",notes:"Practice regression; do not make",
  practice:true,requestId:randomUUID(),catalogRevision:menu.revision,
  lines:[{menuItemId:item.id,quantity:1,milk:"none",temperature:"hot"}]
});
check(normal.status===201,"Normal practice order created for manual-status boundary check");

// Listen to actual server events; acknowledge only a final event we really received.
const streamAbort=new AbortController();
const sse=await fetch(base+"/api/events",{headers:{cookie:first.cookie},signal:streamAbort.signal});
check(sse.status===200,"SSE connected");
let finalEvent=false;
const streamTask=(async()=>{
  let buffer="";
  for await (const bytes of sse.body) {
    buffer+=new TextDecoder().decode(bytes);
    let end;
    while((end=buffer.indexOf("\n\n"))>=0) {
      const event=buffer.slice(0,end);buffer=buffer.slice(end+2);
      if(event.includes("event:diagram.updated")) {
        const line=event.split("\n").find(l=>l.startsWith("data:"));
        if(!line) continue;
        const payload=JSON.parse(line.slice(5));
        if(payload.aggregateId===id&&payload.data?.orderStatus==="complete") finalEvent=true;
      }
    }
  }
})().catch(e=>{if(e.name!=="AbortError") throw e;});
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
let a,b,bad;
for(let i=0;i<45;i++) {
  a=(await visit("/diagram/runs/"+id)).data;
  b=(await visit("/diagram/runs/"+second.data.id)).data;
  bad=(await visit("/diagram/runs/"+invalid.data.id)).data;
  if(a.status==="complete"&&b.status==="complete"&&bad.status==="failed"&&finalEvent) break;
  await sleep(1000);
}
streamAbort.abort();await streamTask;
check(a.status==="complete"&&a.orderStatus==="complete","First demo automatically reached ready for pickup");
check(b.status==="complete"&&b.orderStatus==="complete","Second demo also completed");
check(finalEvent,"Final order completion arrived via real diagram SSE");
check(bad.status==="failed"&&bad.orderId===null,"Invalid quantity recorded failure without creating an order");
check(bad.steps.some(s=>s.state==="failed"&&s.result.includes("between 1 and 10")),"Failure describes real validation result");
check(a.input.quantity===1&&b.input.quantity===2,"Different inputs persisted");
check(a.steps.find(s=>s.id==="persist").result!==b.steps.find(s=>s.id==="persist").result,"Recorded database results differ between inputs");
check(a.steps.every(s=>Number.isInteger(s.durationMs)&&s.durationMs>=0),"Measured durations are nonnegative");
check(a.steps.find(s=>s.id==="prepare").durationMs>=3000,"Demo queue wait measured separately");
check(!a.receiptAcknowledged,"No browser receipt fabricated before acknowledgement");
const ack=await visit("/diagram/runs/"+id+"/received","POST");
check(ack.status===200&&ack.data.receiptAcknowledged,"Final receipt recorded");
check(ack.data.steps.find(s=>s.id==="realtime").state==="done","Browser step completed");
const reack=await visit("/diagram/runs/"+id+"/received","POST");
check(reack.data.version===ack.data.version,"Acknowledgement is idempotent");
const orders=(await visit("/orders")).data.items;
check(orders.filter(o=>[a.orderId,b.orderId].includes(o.id)).length===2,"Re-reading/re-acknowledging created no extra orders");
const manual=await visit("/orders/"+normal.data.id);
check(manual.data.status==="placed","Normal practice order stayed manual");
await visit("/orders/"+normal.data.id+"/cancel","POST",{expectedVersion:manual.data.version,requestId:randomUUID()});
check((await visit("/diagram/runs")).data.items.some(r=>r.id===id),"History survives fresh snapshot requests");
check((await stranger("/diagram/runs")).data.items.length===0,"Run history is owner scoped");
console.log(`PASS: ${checks} live diagram checks (two demo orders, one validation failure, SSE, ownership, idempotency, manual-order boundary).`);
