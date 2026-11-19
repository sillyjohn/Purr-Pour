package com.purrandpour;

import java.util.*;
import java.util.concurrent.*;
import java.time.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.purrandpour.SecurityConfig.Identity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Executable development-only regression suite. Fixtures are removed in finally. */
public final class CoffeeStoreChecks {
    static CoffeeStore store; static JdbcTemplate db; static int checks=0;
    static final String prefix="checks-"+UUID.randomUUID();
    static final Identity admin=new Identity("user:"+prefix+"-admin","admin","Checks",true);
    static final Identity staff=new Identity("user:"+prefix+"-staff","staff","Checks",true);
    static final Identity owner=new Identity("guest:"+prefix+"-owner","customer","Checks",false);
    static final Identity other=new Identity("guest:"+prefix+"-other","customer","Other",false);
    static String request(){return UUID.randomUUID().toString();}
    static void check(boolean value,String message){checks++;if(!value) throw new AssertionError(message);}
    static void fails(int code,Runnable fn){checks++;try{fn.run();throw new AssertionError("Expected HTTP "+code);}catch(ResponseStatusException e){if(e.getStatusCode().value()!=code) throw e;}}
    static long version(Map<String,Object> v){return ((Number)v.get("version")).longValue();}
    static long revision(){return ((Number)store.catalog(false).get("revision")).longValue();}
    static CoffeeController.MenuItemInput item(String name,String category,Long version){
        return new CoffeeController.MenuItemInput(name,"Check fixture",500,true,category,version,request());
    }
    static Map<String,Object> place(String menu,int quantity) {
        return store.place(owner,new CoffeeController.OrderInput("Checks","checks@example.com","",true,request(),revision(),
            List.of(new CoffeeController.OrderLineInput(menu,quantity,"oat","hot"))));
    }
    static Map<String,Object> change(Identity actor,Map<String,Object> order,String status,boolean customer,boolean override) {
        return store.transition(actor,(String)order.get("id"),new CoffeeController.OrderStatusInput(status,version(order),request(),"Integration check"),customer,override);
    }
    @SuppressWarnings("unchecked")
    static List<Map<String,Object>> queue(){return (List<Map<String,Object>>)store.queue(admin).get("orders");}
    public static void main(String[] args)throws Exception {
        var source=new DriverManagerDataSource(System.getenv("COFFEE_JDBC_URL"),System.getenv("COFFEE_DB_USER"),System.getenv("COFFEE_DB_PASSWORD"));
        db=new JdbcTemplate(source);
        store=new CoffeeStore(db,new ObjectMapper().findAndRegisterModules(),new TransactionTemplate(new DataSourceTransactionManager(source)),event -> {});
        // Roll back shared shop settings and outbox/request fixtures after focused checks.
        new TransactionTemplate(new DataSourceTransactionManager(source)).execute(t -> {
            var initial=store.shop();long sv=version(initial);
            fails(403,()->store.updateShop(owner,new CoffeeController.ShopInput("Denied",sv,request())));
            fails(403,()->store.updateShop(staff,new CoffeeController.ShopInput("Denied",sv,request())));
            fails(400,()->store.updateShop(admin,new CoffeeController.ShopInput("   ",sv,request())));
            fails(400,()->store.updateShop(admin,new CoffeeController.ShopInput("\u00a0\u2007\u202f\ufeff",sv,request())));
            fails(400,()->store.updateShop(admin,new CoffeeController.ShopInput("x".repeat(81),sv,request())));
            fails(400,()->store.updateShop(admin,new CoffeeController.ShopInput("Two\nlines",sv,request())));
            var input=new CoffeeController.ShopInput("<b>Checks & coffee</b>",sv,request());
            var saved=store.updateShop(admin,input);
            check(saved.get("subtitle").equals(input.subtitle()),"Subtitle stored as literal text");
            check(version(saved)==sv+1,"Shop version increments");
            var anotherStore=new CoffeeStore(new JdbcTemplate(source),new ObjectMapper().findAndRegisterModules(),new TransactionTemplate(new DataSourceTransactionManager(source)),event -> {});
            check(anotherStore.shop().equals(saved),"Shop reads database, not instance memory");
            check(store.updateShop(admin,input).equals(store.decode(store.encode(saved))),"Shop retry deduplicated");
            fails(409,()->store.updateShop(admin,new CoffeeController.ShopInput("Stale",sv,request())));
            check(db.queryForObject("SELECT count(*) FROM coffee_outbox WHERE payload->>'type'='shop.updated' AND (payload->>'aggregateVersion')::bigint=?",Integer.class,version(saved))>0,"Shop event committed with update");
            t.setRollbackOnly();return null;
        });
        try {
            String menu=(String)store.saveMenu(admin,null,item(prefix,"coffee",null)).get("id");
            var o=place(menu,3);String id=(String)o.get("id");
            check("placed".equals(o.get("status")),"Placed status");
            check(((Number)o.get("totalCents")).intValue()==1500,"Authoritative quantity and price");
            check(queue().get(queue().size()-1).get("id").equals(id),"Append tail");
            fails(404,()->store.detail(other,id,false));
            fails(404,()->change(other,o,"cancelled",true,false));
            fails(403,()->store.queue(owner));
            fails(403,()->store.catalog(true).put("ignored",store.analytics(staff,null,null)));
            fails(403,()->store.saveMenu(staff,null,item("Denied","tea",null)));
            fails(403,()->change(staff,o,"cancelled",false,false));
            fails(403,()->change(owner,o,"inprogress",false,false));
            var start=change(staff,o,"inprogress",false,false);
            fails(409,()->change(owner,o,"cancelled",true,false));
            fails(409,()->change(owner,start,"cancelled",true,false));
            var ready=change(staff,start,"complete",false,false);
            check(ready.get("firstStartedAt")!=null&&ready.get("latestReadyAt")!=null,"Preparation timestamps");
            check(!Boolean.TRUE.equals(ready.get("legacyCollected")),"Readiness is not collection");
            check(((Number)store.me(owner).get("completedOrders")).intValue()==0,"Practice readiness earns no loyalty");
            var noop=change(admin,ready,"complete",false,true);
            check(version(noop)==version(ready),"Same-state is no-op");
            var reopened=change(admin,ready,"placed",false,true);
            check(queue().get(queue().size()-1).get("id").equals(id),"Reopen appends tail");
            check(reopened.get("createdAt").equals(o.get("createdAt")),"Reopen preserves placement");
            var cancelled=change(owner,reopened,"cancelled",true,false);
            check("cancelled".equals(cancelled.get("status")),"Owned placed-only cancellation");
            // Every admin state-to-state combination, including reopening.
            for(String before:List.of("placed","inprogress","complete","cancelled")) {
                var base=change(admin,store.detail(admin,id,true),before,false,true);
                for(String after:List.of("placed","inprogress","complete","cancelled")) {
                    base=change(admin,base,after,false,true);
                    check(base.get("status").equals(after),"Admin unrestricted "+after);
                }
            }
            var audit=store.detail(admin,id,true);
            check(((List<?>)audit.get("history")).size()>10,"Audit retained");
            var safe=store.detail(owner,id,false);
            check(!((Map<?,?>)((List<?>)safe.get("history")).get(0)).containsKey("actor"),"Customer audit redaction");
            // Race: one expected version, exactly one winner.
            var race=place(menu,1);var pool=Executors.newFixedThreadPool(2);var gate=new CountDownLatch(1);
            Callable<Integer> cancelRace=()->{gate.await();try{change(owner,race,"cancelled",true,false);return 200;}catch(ResponseStatusException e){return e.getStatusCode().value();}};
            Callable<Integer> startRace=()->{gate.await();try{change(staff,race,"inprogress",false,false);return 200;}catch(ResponseStatusException e){return e.getStatusCode().value();}};
            var r1=pool.submit(cancelRace);var r2=pool.submit(startRace);gate.countDown();
            int c1=r1.get(15,TimeUnit.SECONDS),c2=r2.get(15,TimeUnit.SECONDS);pool.shutdown();
            check((c1==200&&c2==409)||(c1==409&&c2==200),"Cancellation/preparation exactly one winner");
            // Durable idempotency: exact retry returns recorded result; changed content conflicts.
            var current=store.detail(admin,id,true);
            String request=request();
            var update=new CoffeeController.OrderStatusInput("placed",version(current),request,"Retry check");
            var first=store.transition(admin,id,update,false,true);
            var again=store.transition(admin,id,update,false,true);
            check(store.decode(store.encode(first)).equals(again),"Retry returns canonical recorded response");
            fails(409,()->store.transition(admin,id,new CoffeeController.OrderStatusInput("complete",version(current),request,"Different"),false,true));
            // Reorder exact permutation and stale revision conflicts.
            var q=store.queue(admin);var ids=queue().stream().map(v->(String)v.get("id")).toList();
            long qv=((Number)q.get("queueVersion")).longValue();
            var reordered=store.reorder(admin,new CoffeeController.QueueInput(qv,ids,request()));
            check(((Number)reordered.get("queueVersion")).longValue()==qv+1,"Queue revision increments");
            fails(409,()->store.reorder(admin,new CoffeeController.QueueInput(qv,ids,request())));
            fails(409,()->store.reorder(admin,new CoffeeController.QueueInput(qv+1,List.of(id,id),request())));
            fails(409,()->store.reorder(admin,new CoffeeController.QueueInput(qv+1,List.of(),request())));
            // A full queue is independent of the 50-row order history page.
            var batch=new TransactionTemplate(new DataSourceTransactionManager(source));
            batch.execute(t->{
                db.queryForObject("SELECT id FROM coffee_revisions WHERE id=1 FOR UPDATE",Integer.class);
                long tail=db.queryForObject("SELECT coalesce(max(rank),0) FROM coffee_queue",Long.class);
                for(int i=0;i<105;i++) {
                    String extra=UUID.randomUUID().toString();
                    db.update("INSERT INTO coffee_orders(id,owner_id,request_id,customer_name,email,status,total_cents,lines,created_at) VALUES(?,?,?,?,?,'placed',0,'[]'::jsonb,'2001-01-01T00:00:00Z')",
                        extra,owner.id(),request(),prefix,"checks@example.com");
                    db.update("INSERT INTO coffee_queue(order_id,rank) VALUES(?,?)",extra,tail+i+1);
                }
                db.update("UPDATE coffee_revisions SET queue_version=queue_version+1 WHERE id=1");
                return null;
            });
            check(queue().size()>100,"Full queue is not silently capped");
            int paged=0;String cursor=null;var seen=new HashSet<String>();
            do {
                var page=store.orders(owner,false,cursor,"all","",null,null);
                for(var row:(List<Map<String,Object>>)page.get("items")) check(seen.add((String)row.get("id")),"Pagination has no duplicates");
                paged+=((List<?>)page.get("items")).size();cursor=(String)page.get("nextCursor");
            }while(cursor!=null);
            check(paged==107,"All owned records reachable through stable cursors");
            // Concurrent complete-list writes cannot silently overwrite one another.
            var snapshot=store.queue(admin);
            var full=queue().stream().map(v->(String)v.get("id")).toList();
            long rev=((Number)snapshot.get("queueVersion")).longValue();
            var reorderPool=Executors.newFixedThreadPool(2);var reorderGate=new CountDownLatch(1);
            Callable<Integer> reorderRace=()->{reorderGate.await();try{store.reorder(admin,new CoffeeController.QueueInput(rev,full,request()));return 200;}catch(ResponseStatusException e){return e.getStatusCode().value();}};
            var qr1=reorderPool.submit(reorderRace);var qr2=reorderPool.submit(reorderRace);reorderGate.countDown();
            int qc1=qr1.get(30,TimeUnit.SECONDS),qc2=qr2.get(30,TimeUnit.SECONDS);reorderPool.shutdown();
            check((qc1==200&&qc2==409)||(qc1==409&&qc2==200),"Concurrent queue reorder has one winner");
            long moveRev=((Number)store.queue(admin).get("queueVersion")).longValue();
            store.moveQueue(admin,new CoffeeController.QueueMoveInput(moveRev,id,null,request()));
            check(queue().get(queue().size()-1).get("id").equals(id),"Bounded-size move appends");
            String beforeId=(String)queue().get(0).get("id");
            store.moveQueue(admin,new CoffeeController.QueueMoveInput(moveRev+1,id,beforeId,request()));
            check(queue().get(0).get("id").equals(id),"Bounded-size move-before preserves full membership");
            fails(409,()->store.moveQueue(admin,new CoffeeController.QueueMoveInput(moveRev,id,null,request())));
            // Menu conflict, immutable historical snapshots, archive rejection.
            var m=store.saveMenu(admin,menu,item(prefix+" renamed","tea",1L));
            fails(409,()->store.saveMenu(admin,menu,item("stale","coffee",1L)));
            var lines=(List<Map<String,Object>>)store.detail(owner,id,false).get("lines");
            check(lines.get(0).get("name").equals(prefix)&&lines.get(0).get("category").equals("coffee"),"Immutable line attribution after rename/category change");
            store.archiveMenu(admin,menu,new CoffeeController.VersionInput(version(m),request()));
            fails(409,()->place(menu,1));
            check(((List<?>)store.catalog(false).get("items")).stream().noneMatch(v->((Map<?,?>)v).get("id").equals(menu)),"Archived hidden");
            // Paid analytic fixtures are DB-only, never simulated payment actions.
            db.update("UPDATE coffee_orders SET practice=false,payment_status='paid',status='complete' WHERE id=?",id);
            var analytics=store.analytics(admin,"2000-01-01","2100-01-01");
            var ranks=(List<Map<String,Object>>)analytics.get("rankings");
            var rank=ranks.stream().filter(v->v.get("id").equals(menu)).findFirst().orElseThrow();
            check(((Number)rank.get("units")).longValue()==3,"Analytics quantities and archived ranking");
            var cats=(List<Map<String,Object>>)analytics.get("categoryTotals");
            check(cats.stream().anyMatch(v->v.get("id").equals("coffee")),"Immutable category report");
            var empty=store.analytics(admin,"2099-01-01","2099-01-02");
            check(((Number)empty.get("unitsSold")).longValue()==0,"Empty analytics zeros");
            fails(400,()->store.analytics(admin,"2026-03-09","2026-03-08"));
            var dst=store.analytics(admin,"2026-03-08","2026-03-09");
            check(dst.get("timezone").equals("America/Los_Angeles"),"DST-aware period");
            System.out.println("PASS: "+checks+" domain integration checks");
        } finally {
            // Only this run's explicitly named fixture identities/items are removed.
            var transaction=new TransactionTemplate(new DataSourceTransactionManager(source));
            transaction.execute(t->{
                db.queryForObject("SELECT id FROM coffee_revisions WHERE id=1 FOR UPDATE",Integer.class);
                db.update("DELETE FROM coffee_outbox WHERE owner_id=?",owner.id());
                db.update("DELETE FROM coffee_queue WHERE order_id IN (SELECT id FROM coffee_orders WHERE owner_id=?)",owner.id());
                db.update("DELETE FROM coffee_history WHERE order_id IN (SELECT id FROM coffee_orders WHERE owner_id=?)",owner.id());
                db.update("DELETE FROM coffee_order_lines WHERE order_id IN (SELECT id FROM coffee_orders WHERE owner_id=?)",owner.id());
                db.update("DELETE FROM coffee_orders WHERE owner_id=?",owner.id());
                for(var actor:List.of(admin,staff,owner,other)) {db.update("DELETE FROM coffee_requests WHERE actor=?",actor.id());db.update("DELETE FROM coffee_customers WHERE id=?",actor.id());}
                db.update("DELETE FROM coffee_menu WHERE data->>'name' LIKE ?",prefix+"%");
                db.update("UPDATE coffee_revisions SET queue_version=queue_version+1,catalog_revision=catalog_revision+1 WHERE id=1");
                return null;
            });
        }
    }
}
