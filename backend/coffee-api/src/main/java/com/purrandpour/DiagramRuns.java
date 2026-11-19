package com.purrandpour;

import com.purrandpour.SecurityConfig.Identity;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.server.ResponseStatusException;

/** Durable, owner-scoped demonstration runs. Normal practice orders are never selected by this worker. */
@Service
public class DiagramRuns {
    public record Input(@NotBlank @Size(max=80) String menuItemId, int quantity,
        @NotNull @Min(1) Long catalogRevision, @NotBlank @Size(min=10,max=100) String requestId) {}
    private static final Logger log=LoggerFactory.getLogger(DiagramRuns.class);
    private final JdbcTemplate db;
    private final CoffeeStore store;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher signals;
    private final DemandWorker demoWorker;
    public DiagramRuns(JdbcTemplate db,CoffeeStore store,TransactionTemplate tx,ApplicationEventPublisher signals) {
        this.db=db;this.store=store;this.tx=tx;this.signals=signals;
        demoWorker=new DemandWorker("coffee-diagram",this::drainRuns);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverPendingRuns() { demoWorker.wake(); }

    @TransactionalEventListener(fallbackExecution = true)
    public void runCommitted(WorkerSignals.DiagramReady ignored) { demoWorker.wake(); }

    private Instant drainRuns() {
        advance();
        Timestamp next=db.queryForObject("SELECT min(next_at) FROM coffee_diagram_runs WHERE status IN ('queued','running')",Timestamp.class);
        return next==null ? null : next.toInstant();
    }

    @PreDestroy
    public void close() { demoWorker.close(); }

    private Map<String,Object> row(Map<String,Object> r) {
        var result=new LinkedHashMap<String,Object>();
        result.put("id",r.get("id"));result.put("status",r.get("status"));result.put("version",r.get("version"));
        result.put("createdAt",((Timestamp)r.get("created_at")).toInstant().toString());
        result.put("updatedAt",((Timestamp)r.get("updated_at")).toInstant().toString());
        var input=store.decode(r.get("input").toString());
        result.put("input",Map.of("menuItemId",input.get("menuItemId"),"quantity",input.get("quantity")));
        result.put("steps",steps(r));result.put("orderId",r.get("order_id"));
        result.put("orderNumber",null);result.put("orderStatus",null);
        if(r.get("order_id")!=null) {
            var orders=db.queryForList("SELECT number,status FROM coffee_orders WHERE id=?",r.get("order_id"));
            if(!orders.isEmpty()) {result.put("orderNumber",String.format("%04d",((Number)orders.get(0).get("number")).longValue()));result.put("orderStatus",orders.get(0).get("status"));}
        }
        result.put("receiptAcknowledged",r.get("receipt_acknowledged"));return result;
    }
    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> steps(Map<String,Object> r) {
        return new ArrayList<>((List<Map<String,Object>>)store.decode("{\"steps\":"+r.get("steps")+"}").get("steps"));
    }
    public Map<String,Object> list(Identity who) {
        return tx.execute(t->Map.of("items",db.queryForList("SELECT * FROM coffee_diagram_runs WHERE owner_id=? ORDER BY created_at DESC LIMIT 20",who.id()).stream().map(this::row).toList()));
    }
    public Map<String,Object> get(Identity who,String id) {
        var rows=db.queryForList("SELECT * FROM coffee_diagram_runs WHERE id=? AND owner_id=?",id,who.id());
        if(rows.isEmpty()) throw CoffeeStore.fail(404,"Diagram run not found");
        return row(rows.get(0));
    }
    private Map<String,Object> step(String id,String layer,String label,String result,String state,Instant at,long duration) {
        return new LinkedHashMap<>(Map.of("id",id,"layer",layer,"label",label,"result",result,"state",state,
            "startedAt",at.toString(),"durationMs",Math.max(0,duration)));
    }
    private void replace(List<Map<String,Object>> steps,Map<String,Object> step) {
        steps.removeIf(s->s.get("id").equals(step.get("id")));steps.add(step);
    }
    public Map<String,Object> start(Identity who,Input input,long gatewayMs) {
        return tx.execute(t->{
            store.lock();
            var prior=db.queryForList("SELECT * FROM coffee_diagram_runs WHERE owner_id=? AND request_id=?",who.id(),input.requestId());
            if(!prior.isEmpty()) {
                if(!store.decode(prior.get(0).get("input").toString()).equals(store.decode(store.encode(input))))
                    throw CoffeeStore.fail(409,"This run request ID was used with different input.");
                return row(prior.get(0));
            }
            if(db.queryForObject("SELECT count(*) FROM coffee_diagram_runs WHERE owner_id=? AND created_at>now()-interval '1 hour'",Integer.class,who.id())>=20)
                throw CoffeeStore.fail(429,"Demo limit reached. Please try again later.");
            String id=UUID.randomUUID().toString();Instant now=Instant.now();
            var steps=new ArrayList<Map<String,Object>>();
            steps.add(step("request","page","Request received","Received "+input.quantity()+" selected item(s) from the browser. No payment details requested.","done",now,0));
            steps.add(step("gateway","gateway","Verify visitor","Authentication gateway established an account or signed guest identity.","done",now.minusMillis(gatewayMs),gatewayMs));
            steps.add(step("validate","server","Validate order","Waiting for the Java demo worker.","running",now,0));
            db.update("INSERT INTO coffee_diagram_runs(id,owner_id,request_id,input,steps) VALUES(?,?,?,?::jsonb,?::jsonb)",id,who.id(),input.requestId(),store.encode(input),store.encode(steps));
            notify(who.id(),id);
            signals.publishEvent(new WorkerSignals.DiagramReady());
            return get(who,id);
        });
    }
    private void notify(String owner,String id) {
        var r=db.queryForMap("SELECT version,order_id FROM coffee_diagram_runs WHERE id=?",id);
        String status="";
        if(r.get("order_id")!=null) status=db.queryForObject("SELECT status FROM coffee_orders WHERE id=?",String.class,r.get("order_id"));
        store.event(owner,"diagram.updated",id,((Number)r.get("version")).longValue(),Map.of("orderStatus",status));
    }
    private void save(Map<String,Object> r,List<Map<String,Object>> steps,String phase,String status,int delay) {
        db.update("UPDATE coffee_diagram_runs SET steps=?::jsonb,phase=?,status=?,version=version+1,updated_at=now(),next_at=now()+(? * interval '1 second') WHERE id=?",
            store.encode(steps),phase,status,delay,r.get("id"));
        notify((String)r.get("owner_id"),(String)r.get("id"));
    }
    public Map<String,Object> received(Identity who,String id) {
        return tx.execute(t->{
            store.lock();
            get(who,id);
            var r=db.queryForMap("SELECT * FROM coffee_diagram_runs WHERE id=? FOR UPDATE",id);
            if(Boolean.TRUE.equals(r.get("receipt_acknowledged"))) return row(r);
            if(!"complete".equals(r.get("status"))) throw CoffeeStore.fail(409,"The demo has not completed.");
            var steps=steps(r);
            var pending=steps.stream().filter(s->s.get("id").equals("realtime")).findFirst().orElseThrow();
            Instant sent=Instant.parse((String)pending.get("startedAt"));
            replace(steps,step("realtime","page","Browser received update","Browser acknowledged the final SSE notification. Timing includes delivery, snapshot fetch and acknowledgement.","done",sent,java.time.Duration.between(sent,Instant.now()).toMillis()));
            db.update("UPDATE coffee_diagram_runs SET receipt_acknowledged=true WHERE id=?",id);
            save(r,steps,"complete","complete",0);
            return get(who,id);
        });
    }
    public void advance() {
        // Claim under the same metadata-first lock order as normal order writes.
        // A transaction rollback leaves the run due for retry, never half-advances an order.
        for(int i=0;i<5;i++) {
            final String[] selected={null};
            Instant started=Instant.now();long timer=System.nanoTime();
            try {
                Boolean changed=tx.execute(t->{
                    store.lock();
                    var rows=db.queryForList("SELECT * FROM coffee_diagram_runs WHERE status IN ('queued','running') AND next_at<=now() ORDER BY next_at LIMIT 1 FOR UPDATE SKIP LOCKED");
                    if(rows.isEmpty()) return false;
                    var r=rows.get(0);
                    selected[0]=(String)r.get("id");
                    process(r);
                    return true;
                });
                if(!Boolean.TRUE.equals(changed)) break;
            } catch(Exception e) {
                log.warn("Diagram worker stopped a run after {}",e.getClass().getSimpleName());
                if(selected[0]==null) throw e;
                // The failed operation rolled back; record its failure in a fresh transaction.
                try {tx.executeWithoutResult(t->{
                    store.lock();
                    var r=db.queryForMap("SELECT * FROM coffee_diagram_runs WHERE id=? FOR UPDATE",selected[0]);
                    fail(r,e instanceof ResponseStatusException rejection && rejection.getReason()!=null ? rejection.getReason() :
                        "The server could not finish this operation. Your recorded input was preserved.",started,(System.nanoTime()-timer)/1_000_000);
                });} catch(Exception recording) {log.warn("Could not record diagram failure: {}",recording.getClass().getSimpleName());throw recording;}
            }
        }
    }
    private void fail(Map<String,Object> r,String message,Instant started,long duration) {
        var steps=steps(r);String phase=(String)r.get("phase");
        String id=switch(phase) {case "queued"->"validate";case "validated"->"persist";case "placed"->"prepare";default->"ready";};
        replace(steps,step(id,phase.equals("validated")?"database":"server","Request stopped",message+" No charge was made. Start a new run after correcting the input.","failed",started,duration));
        save(r,steps,"failed","failed",0);
    }
    private void process(Map<String,Object> r) {
        String id=(String)r.get("id"),owner=(String)r.get("owner_id"),phase=(String)r.get("phase");
        var who=new Identity(owner,"customer","Diagram guest",false);
        var input=store.decode(r.get("input").toString());var steps=steps(r);
        Instant at=Instant.now();long timer=System.nanoTime();
        if(phase.equals("queued")) {
            int qty=((Number)input.get("quantity")).intValue();
            if(qty<1||qty>10) throw CoffeeStore.fail(400,"Quantity must be between 1 and 10; no order was created.");
            var catalog=store.catalog(false);
            if(((Number)input.get("catalogRevision")).longValue()!=((Number)catalog.get("revision")).longValue())
                throw CoffeeStore.fail(409,"Menu changed; reload current items before starting a new run.");
            @SuppressWarnings("unchecked") var items=(List<Map<String,Object>>)catalog.get("items");
            var item=items.stream().filter(m->m.get("id").equals(input.get("menuItemId"))&&Boolean.TRUE.equals(m.get("available"))).findFirst();
            if(item.isEmpty()) throw CoffeeStore.fail(409,"Selected menu item is unavailable; no order was created.");
            replace(steps,step("validate","server","Validate order","Validated "+qty+" × "+item.get().get("name")+" against the current menu.","done",at,(System.nanoTime()-timer)/1_000_000));
            steps.add(step("persist","database","Save practice order","Waiting for the database write.","running",Instant.now(),0));
            save(r,steps,"validated","running",1);return;
        }
        if(phase.equals("validated")) {
            var order=store.place(who,new CoffeeController.OrderInput("Diagram guest","demo@example.invalid","Diagram demo • automatic status changes • DO NOT MAKE",true,"diagram:"+id,((Number)input.get("catalogRevision")).longValue(),
                List.of(new CoffeeController.OrderLineInput((String)input.get("menuItemId"),((Number)input.get("quantity")).intValue(),"none","hot"))));
            db.update("UPDATE coffee_diagram_runs SET order_id=? WHERE id=?",order.get("id"),id);
            replace(steps,step("persist","database","Save practice order","Saved practice order #"+order.get("number")+", "+input.get("quantity")+" unit(s), total "+order.get("totalCents")+" cents; wrote queue, audit history and event outbox.","done",at,(System.nanoTime()-timer)/1_000_000));
            steps.add(step("payments","services","Payments","Stripe is not connected and was not called. No charge; no loyalty awarded.","skipped",Instant.now(),0));
            steps.add(step("prepare","server","Demo queue wait","Only this diagram order will start automatically after a short demo wait.","running",Instant.now(),0));
            save(r,steps,"placed","running",4);return;
        }
        var order=store.detail(who,(String)r.get("order_id"),false);
        String before=(String)order.get("status");
        if(before.equals("cancelled")) {
            steps.stream().filter(s->s.get("state").equals("running")).forEach(s->{s.put("state","skipped");s.put("result","Skipped because this order was cancelled.");});
            steps.add(step("cancelled","server","Order cancelled","The customer or staff cancelled this practice order; automation stopped.","done",at,0));
            save(r,steps,"cancelled","cancelled",0);return;
        }
        String next=phase.equals("placed")?"inprogress":"complete";
        // Respect manual interventions rather than overriding them.
        if(!(phase.equals("placed")&&before.equals("placed")||phase.equals("inprogress")&&before.equals("inprogress"))) {
            fail(r,"Order was changed manually; demo automation stopped.",at,(System.nanoTime()-timer)/1_000_000);return;
        }
        var worker=new Identity("system:diagram-demo","staff","Diagram demo worker",true);
        store.transition(worker,(String)order.get("id"),new CoffeeController.OrderStatusInput(next,((Number)order.get("version")).longValue(),
            "diagram:"+id+":"+next,"Diagram-only practice automation; no actual preparation"),false,false);
        String stepId=phase.equals("placed")?"prepare":"ready";
        Instant waiting=Instant.parse((String)steps.stream().filter(s->s.get("id").equals(stepId)).findFirst().orElseThrow().get("startedAt"));
        replace(steps,step(stepId,"server",phase.equals("placed")?"Demo queue wait":"Demo preparation wait",
            "Updated saved order status to "+next+". Includes the deliberate demo wait; this is not actual coffee preparation.","done",waiting,java.time.Duration.between(waiting,Instant.now()).toMillis()));
        if(next.equals("inprogress")) {
            steps.add(step("ready","server","Demo preparation wait","Waiting to mark this demo ready for pickup.","running",Instant.now(),0));
            save(r,steps,"inprogress","running",4);
        } else {
            steps.add(step("realtime","page","Browser update","Complete means ready for pickup. Order and diagram events were committed to the outbox; awaiting browser SSE receipt. Reload restores snapshots, not an SSE receipt claim.","running",Instant.now(),0));
            save(r,steps,"complete","complete",0);
        }
    }

    @RestController
    @RequestMapping("/api/diagram/runs")
    public static class Controller {
        private final DiagramRuns runs;
        public Controller(DiagramRuns runs) {this.runs=runs;}
        @GetMapping public Map<String,Object> list(@AuthenticationPrincipal Identity who) {return runs.list(who);}
        @GetMapping("/{id}") public Map<String,Object> get(@AuthenticationPrincipal Identity who,@PathVariable String id) {return runs.get(who,id);}
        @PostMapping @ResponseStatus(HttpStatus.ACCEPTED)
        public Map<String,Object> start(@AuthenticationPrincipal Identity who,@Valid @RequestBody Input input,
            @RequestHeader(value="X-Coffee-Gateway-Ms",defaultValue="0") long gatewayMs) {
            return runs.start(who,input,Math.min(60000,Math.max(0,gatewayMs)));
        }
        @PostMapping("/{id}/received") public Map<String,Object> received(@AuthenticationPrincipal Identity who,@PathVariable String id) {return runs.received(who,id);}
    }
}
