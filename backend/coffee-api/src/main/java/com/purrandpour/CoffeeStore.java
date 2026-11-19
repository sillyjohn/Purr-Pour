package com.purrandpour;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.purrandpour.SecurityConfig.Identity;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.HashSet;
import java.util.function.Supplier;
import java.time.LocalDate;
import java.time.ZoneId;
import java.sql.Timestamp;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CoffeeStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher signals;

    public CoffeeStore(JdbcTemplate db, ObjectMapper json, TransactionTemplate tx, ApplicationEventPublisher signals) {
        this.db = db;
        this.json = json;
        this.tx = tx;
        this.signals = signals;
    }

    public Map<String, Object> decode(String text) {
        try { return json.readValue(text, new TypeReference<Map<String, Object>>() {}); }
        catch (Exception e) { throw new IllegalStateException("Invalid stored document", e); }
    }

    public String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException("Document serialization failed", e); }
    }

    public Map<String,Object> catalog(boolean archived) {
        return tx.execute(t -> {
            lock();
            var items = db.query("SELECT * FROM coffee_menu "+(archived ? "" : "WHERE archived_at IS NULL ")+"ORDER BY data->>'category',id", this::menuRow);
            return Map.of("items",items,"revision",revision("catalog_revision"));
        });
    }

    public Map<String,Object> shop() {
        return db.queryForObject("SELECT subtitle,version FROM coffee_shop WHERE id=1",
            (rs,n)->Map.of("subtitle",rs.getString("subtitle"),"version",rs.getLong("version")));
    }

    public Map<String,Object> updateShop(Identity who,CoffeeController.ShopInput input) {
        requireAdmin(who);
        if(input.subtitle()==null || input.subtitle().isEmpty() ||
            input.subtitle().codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c) || c==0xfeff))
            throw fail(400,"Subtitle must not be blank.");
        if(input.subtitle().length()>80) throw fail(400,"Subtitle must be 80 characters or fewer.");
        if(input.subtitle().codePoints().anyMatch(Character::isISOControl)) throw fail(400,"Subtitle must be a single line without control characters.");
        if(input.expectedVersion()==null || input.expectedVersion()<1 || input.requestId()==null ||
            input.requestId().isBlank() || input.requestId().length()<10 || input.requestId().length()>100) throw fail(400,"A current version and request ID are required.");
        return mutate(who,"shop",input.requestId(),input,()->{
            var current=shop();
            if(((Number)current.get("version")).longValue()!=input.expectedVersion()) throw fail(409,"Subtitle changed. Reload the saved subtitle before saving.");
            String subtitle=input.subtitle().strip();
            if(subtitle.equals(current.get("subtitle"))) return current;
            db.update("UPDATE coffee_shop SET subtitle=?,version=version+1 WHERE id=1",subtitle);
            var saved=shop();
            event("*","shop.updated","shop",((Number)saved.get("version")).longValue(),Map.of());
            return saved;
        });
    }

    private Map<String,Object> menuRow(ResultSet rs,int n) throws SQLException {
        var value=decode(rs.getString("data"));
        value.put("version",rs.getLong("version"));
        value.put("archived",rs.getTimestamp("archived_at")!=null);
        value.put("catalogRevision",revision("catalog_revision"));
        return value;
    }

    public List<Map<String, Object>> pets() {
        return db.query("SELECT data FROM coffee_pets ORDER BY (data->>'unlockAt')::int", (rs, n) -> decode(rs.getString(1)));
    }

    public Map<String, Object> me(Identity identity) {
        db.update("INSERT INTO coffee_customers(id) VALUES (?) ON CONFLICT DO NOTHING", identity.id());
        Map<String, Object> prefs = db.queryForObject("SELECT preferences FROM coffee_customers WHERE id=?", (rs, n) -> decode(rs.getString(1)), identity.id());
        Integer completed = db.queryForObject("SELECT count(*) FROM coffee_orders WHERE owner_id=? AND practice=false AND payment_status='paid' AND legacy_collected=true", Integer.class, identity.id());
        List<String> unlocked = pets().stream().filter(p -> ((Number) p.get("unlockAt")).intValue() <= completed).map(p -> (String) p.get("id")).toList();
        String selected = (String) prefs.getOrDefault("selectedPet", "miso");
        if (!unlocked.contains(selected)) selected = "miso";
        return Map.of("signedIn", identity.signedIn(), "name", identity.name(), "role", identity.role(),
                "completedOrders", completed, "selectedPet", selected, "unlockedPets", unlocked,
                "reducedMotion", prefs.getOrDefault("reducedMotion", false), "soundEnabled", prefs.getOrDefault("soundEnabled", false));
    }

    public Map<String, Object> preferences(Identity identity, CoffeeController.PreferencesInput input) {
        return tx.execute(t -> {
            Map<String, Object> current = me(identity);
            db.queryForObject("SELECT id FROM coffee_customers WHERE id=? FOR UPDATE", String.class, identity.id());
            if (input.selectedPet() != null && !((List<?>) current.get("unlockedPets")).contains(input.selectedPet())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This barista has not been unlocked yet");
            }
            Map<String, Object> prefs = db.queryForObject("SELECT preferences FROM coffee_customers WHERE id=?", (rs, n) -> decode(rs.getString(1)), identity.id());
            if (input.selectedPet() != null) prefs.put("selectedPet", input.selectedPet());
            if (input.reducedMotion() != null) prefs.put("reducedMotion", input.reducedMotion());
            if (input.soundEnabled() != null) prefs.put("soundEnabled", input.soundEnabled());
            db.update("UPDATE coffee_customers SET preferences=?::jsonb WHERE id=?", encode(prefs), identity.id());
            return me(identity);
        });
    }

    private Map<String, Object> orderRow(ResultSet rs, int n) throws SQLException {
        var value = new LinkedHashMap<String, Object>();
        value.put("id", rs.getString("id"));
        value.put("number", String.format("%04d", rs.getLong("number")));
        value.put("customerName", rs.getString("customer_name"));
        value.put("status", rs.getString("status"));
        value.put("totalCents", rs.getInt("total_cents"));
        value.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
        value.put("practice", rs.getBoolean("practice"));
        value.put("paymentStatus", rs.getString("payment_status"));
        value.put("notes", rs.getString("notes"));
        value.put("version",rs.getLong("version"));
        value.put("updatedAt",rs.getTimestamp("updated_at").toInstant().toString());
        value.put("legacyCollected",rs.getBoolean("legacy_collected"));
        value.put("firstStartedAt",timestamp(rs,"first_started_at"));
        value.put("latestReadyAt",timestamp(rs,"latest_ready_at"));
        value.put("latestStartedAt",timestamp(rs,"latest_started_at"));
        value.put("firstReadyAt",timestamp(rs,"first_ready_at"));
        value.put("queueVersion",revision("queue_version"));
        var positions=db.queryForList("SELECT position FROM (SELECT order_id,row_number() OVER(ORDER BY rank) AS position FROM coffee_queue) q WHERE order_id=?",Long.class,rs.getString("id"));
        value.put("queuePosition",positions.isEmpty()?null:positions.get(0));
        value.put("history",List.of());
        try { value.put("lines", json.readValue(rs.getString("lines"), List.class)); }
        catch (Exception e) { throw new SQLException("Invalid stored order", e); }
        return value;
    }

    private String timestamp(ResultSet rs,String column) throws SQLException {
        var ts=rs.getTimestamp(column); return ts==null?null:ts.toInstant().toString();
    }

    public void requireAdmin(Identity who) {
        if (!who.signedIn() || !"admin".equals(who.role())) throw fail(403,"Admin access required");
    }
    private void requireStaff(Identity who) {
        if (!who.signedIn() || !List.of("staff","admin").contains(who.role())) throw fail(403,"Staff access required");
    }
    static ResponseStatusException fail(int status,String message) { return new ResponseStatusException(HttpStatus.valueOf(status),message); }
    // Every write and consistent queue/catalog snapshot locks metadata first.
    void lock() { db.queryForObject("SELECT id FROM coffee_revisions WHERE id=1 FOR UPDATE",Integer.class); }
    private long revision(String field) {
        if (!List.of("queue_version","catalog_revision").contains(field)) throw new IllegalArgumentException();
        return db.queryForObject("SELECT "+field+" FROM coffee_revisions WHERE id=1",Long.class);
    }
    private void bumpQueue() {
        db.update("UPDATE coffee_revisions SET queue_version=queue_version+1 WHERE id=1");
        event("*","queue.updated","queue",revision("queue_version"),Map.of());
    }
    private Map<String,Object> mutate(Identity who,String operation,String request,Object input,Supplier<Map<String,Object>> action) {
        return tx.execute(t -> {
            lock();
            var prior=db.queryForList("SELECT fingerprint,response FROM coffee_requests WHERE actor=? AND operation=? AND request_id=?",who.id(),operation,request);
            var fingerprint=decode(encode(input));
            if (!prior.isEmpty()) {
                if (!decode(prior.get(0).get("fingerprint").toString()).equals(fingerprint)) throw fail(409,"Request ID was already used with different input");
                return decode(prior.get(0).get("response").toString());
            }
            var result=action.get();
            db.update("INSERT INTO coffee_requests(actor,operation,request_id,fingerprint,response) VALUES(?,?,?,?::jsonb,?::jsonb)",
                who.id(),operation,request,encode(input),encode(result));
            return result;
        });
    }
    public Map<String,Object> orders(Identity who,boolean staff,String cursor,String status,String search,String start,String end) {
        if(staff) requireStaff(who);
        if(!List.of("all","active","history","placed","inprogress","complete","cancelled").contains(status)) throw fail(400,"Unknown status filter");
        if(search.length()>80) throw fail(400,"Search is too long");
        StringBuilder sql=new StringBuilder("SELECT * FROM coffee_orders WHERE true");
        var args=new ArrayList<Object>();
        if(!staff) {sql.append(" AND owner_id=?");args.add(who.id());}
        if(status.equals("active")) sql.append(" AND status IN ('placed','inprogress')");
        else if(status.equals("history")) sql.append(" AND status IN ('complete','cancelled')");
        else if(!status.equals("all")) {sql.append(" AND status=?");args.add(status);}
        if(!search.isBlank()) {sql.append(" AND (customer_name ILIKE ? OR number::text ILIKE ?)");args.add("%"+search+"%");args.add("%"+search+"%");}
        try {
            if(start!=null) {sql.append(" AND created_at>=?"); args.add(Timestamp.from(Instant.parse(start)));}
            if(end!=null) {sql.append(" AND created_at<?"); args.add(Timestamp.from(Instant.parse(end)));}
            if(start!=null&&end!=null&&!Instant.parse(start).isBefore(Instant.parse(end))) throw fail(400,"Start must precede end");
            if(cursor!=null&&!cursor.isBlank()) {
                String[] parts=new String(java.util.Base64.getUrlDecoder().decode(cursor),java.nio.charset.StandardCharsets.UTF_8).split("\\|");
                if(parts.length!=2) throw new IllegalArgumentException();
                sql.append(" AND (created_at,id)<(?,?)");args.add(Timestamp.from(Instant.parse(parts[0])));args.add(parts[1]);
            }
        } catch(IllegalArgumentException|java.time.DateTimeException e) {throw fail(400,"Invalid date or cursor");}
        sql.append(" ORDER BY created_at DESC,id DESC LIMIT 51");
        return tx.execute(t -> {
            lock();
            var rows=db.query(sql.toString(),this::orderRow,args.toArray());
            String next=null;
            if(rows.size()>50) {
                rows=new ArrayList<>(rows.subList(0,50)); var last=rows.get(49);
                next=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString((last.get("createdAt")+"|"+last.get("id")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            var page=new LinkedHashMap<String,Object>();page.put("items",rows);page.put("nextCursor",next);return page;
        });
    }
    public Map<String,Object> detail(Identity who,String id,boolean staff) {
        if(staff) requireStaff(who);
        return tx.execute(t -> {
            lock();
            var found=db.query("SELECT * FROM coffee_orders WHERE id=?"+(staff?"":" AND owner_id=?"),this::orderRow,staff?new Object[]{id}:new Object[]{id,who.id()});
            if(found.isEmpty()) throw fail(404,"Order not found");
            var order=found.get(0);
            order.put("history",db.query("SELECT * FROM coffee_history WHERE order_id=? ORDER BY version",(rs,n)->{
                var h=new LinkedHashMap<String,Object>();
                h.put("status",rs.getString("status"));h.put("at",rs.getTimestamp("at").toInstant().toString());h.put("version",rs.getLong("version"));
                if(staff) {h.put("beforeStatus",rs.getString("before_status"));h.put("actor",rs.getString("actor"));h.put("role",rs.getString("role"));h.put("reason",rs.getString("reason"));h.put("requestId",rs.getString("request_id"));}
                return h;
            },id));
            return order;
        });
    }
    public Map<String,Object> place(Identity who,CoffeeController.OrderInput input) {
        if(!input.practice()) throw fail(503,"Payments are not connected. No charge was made. Use a practice order.");
        return mutate(who,"place",input.requestId(),input,()->{
            // Preserve retries of orders made before request fingerprints were introduced.
            if(!db.queryForList("SELECT id FROM coffee_orders WHERE owner_id=? AND request_id=?",who.id(),input.requestId()).isEmpty())
                throw fail(409,"This legacy request already exists. Refresh your tickets.");
            if(input.catalogRevision()!=revision("catalog_revision")) throw fail(409,"Menu changed. Review current prices and availability before placing again.");
            int recent=db.queryForObject("SELECT count(*) FROM coffee_orders WHERE owner_id=? AND created_at>now()-interval '1 hour'",Integer.class,who.id());
            if(recent>=20) throw fail(429,"Practice order limit reached");
            var keys=new HashSet<String>(); var lines=new ArrayList<Map<String,Object>>();int total=0;
            for(var line:input.lines()) {
                if(!keys.add(line.menuItemId()+"|"+line.milk()+"|"+line.temperature())) throw fail(400,"Duplicate line customization");
                var found=db.query("SELECT * FROM coffee_menu WHERE id=? AND archived_at IS NULL",this::menuRow,line.menuItemId());
                if(found.isEmpty()||!Boolean.TRUE.equals(found.get(0).get("available"))) throw fail(409,"An item is unavailable. Review your tab.");
                var item=found.get(0);int price=((Number)item.get("priceCents")).intValue();total+=price*line.quantity();
                lines.add(Map.of("menuItemId",line.menuItemId(),"category",item.get("category"),"name",item.get("name"),
                    "quantity",line.quantity(),"unitPriceCents",price,"milk",line.milk(),"temperature",line.temperature()));
            }
            String id=UUID.randomUUID().toString();
            db.update("INSERT INTO coffee_orders(id,owner_id,request_id,customer_name,email,status,total_cents,practice,payment_status,notes,lines) VALUES(?,?,?,?,?,'placed',?,true,'practice',?,?::jsonb)",
                id,who.id(),input.requestId(),input.customerName().strip(),input.email().strip(),total,input.notes()==null?"":input.notes(),encode(lines));
            for(int i=0;i<lines.size();i++) {
                var l=lines.get(i);
                db.update("INSERT INTO coffee_order_lines VALUES(?,?,?,?,?,?,?,?::jsonb)",id,i+1,l.get("menuItemId"),l.get("name"),l.get("category"),l.get("quantity"),l.get("unitPriceCents"),encode(l));
            }
            db.update("INSERT INTO coffee_queue SELECT ?,coalesce(max(rank),0)+1 FROM coffee_queue",id);
            bumpQueue();history(who,id,null,"placed","Order placed",input.requestId());
            var result=detail(who,id,false);orderEvent(who.id(),result);return result;
        });
    }
    private void history(Identity who,String id,String before,String status,String reason,String request) {
        db.update("INSERT INTO coffee_history(order_id,version,before_status,status,actor,role,reason,request_id) SELECT id,version,?,?,?,?,?,? FROM coffee_orders WHERE id=?",
            before,status,who.id(),who.role(),reason,request,id);
    }
    public Map<String,Object> transition(Identity who,String id,CoffeeController.OrderStatusInput input,boolean customer,boolean admin) {
        if(admin) requireAdmin(who);else if(!customer) requireStaff(who);
        if(!List.of("placed","inprogress","complete","cancelled").contains(input.status())) throw fail(400,"Unknown status");
        return mutate(who,(customer?"cancel:":admin?"override:":"forward:")+id,input.requestId(),input,()->{
            var found=db.query("SELECT * FROM coffee_orders WHERE id=?"+(customer?" AND owner_id=?":"")+" FOR UPDATE",this::orderRow,customer?new Object[]{id,who.id()}:new Object[]{id});
            if(found.isEmpty()) throw fail(404,"Order not found");
            var order=found.get(0);String before=(String)order.get("status");String next=input.status();
            if(((Number)order.get("version")).longValue()!=input.expectedVersion()) throw fail(409,"Order changed. Refresh before trying again.");
            if(customer&&!before.equals("placed")) throw fail(409,"Preparation has started. This order can no longer be cancelled.");
            if(before.equals(next)) return detail(who,id,!customer);
            if(!customer&&!admin&&!(before.equals("placed")&&next.equals("inprogress")||before.equals("inprogress")&&next.equals("complete"))) throw fail(403,"Staff may only start preparation or mark ready");
            db.update("""
                UPDATE coffee_orders SET status=?,version=version+1,updated_at=now(),
                  first_started_at=CASE WHEN ?='inprogress' THEN coalesce(first_started_at,now()) ELSE first_started_at END,
                  latest_started_at=CASE WHEN ?='inprogress' THEN now() ELSE latest_started_at END,
                  first_ready_at=CASE WHEN ?='complete' THEN coalesce(first_ready_at,now()) ELSE first_ready_at END,
                  latest_ready_at=CASE WHEN ?='complete' THEN now() ELSE latest_ready_at END WHERE id=?
                """,next,next,next,next,next,id);
            boolean was=List.of("placed","inprogress").contains(before),active=List.of("placed","inprogress").contains(next);
            if(was&&!active) db.update("DELETE FROM coffee_queue WHERE order_id=?",id);
            if(!was&&active) db.update("INSERT INTO coffee_queue SELECT ?,coalesce(max(rank),0)+1 FROM coffee_queue",id);
            if(was!=active) bumpQueue();
            history(who,id,before,next,input.reason().strip(),input.requestId());
            var result=detail(who,id,!customer);
            var owner=db.queryForObject("SELECT owner_id FROM coffee_orders WHERE id=?",String.class,id);
            orderEvent(owner,result);return result;
        });
    }
    private void orderEvent(String owner,Map<String,Object> order) {
        // Invalidation only: contact, actor, names and other customers' orders never cross audiences.
        event(owner,"order.updated",(String)order.get("id"),((Number)order.get("version")).longValue(),
            Map.of("id",order.get("id"),"status",order.get("status"),"version",order.get("version")));
    }
    void event(String owner,String type,String aggregate,long version,Map<String,Object> data) {
        String id=UUID.randomUUID().toString();
        db.update("INSERT INTO coffee_outbox(id,owner_id,payload) VALUES(?,?,?::jsonb)",id,owner,
            encode(Map.of("eventId",id,"type",type,"aggregateId",aggregate,"aggregateVersion",version,"occurredAt",Instant.now().toString(),"data",data)));
        signals.publishEvent(new WorkerSignals.OutboxReady());
    }
    public Map<String,Object> queue(Identity who) {
        requireStaff(who);
        return tx.execute(t->{lock();return Map.of("queueVersion",revision("queue_version"),"orders",db.query("SELECT o.* FROM coffee_queue q JOIN coffee_orders o ON o.id=q.order_id ORDER BY q.rank",this::orderRow));});
    }
    public Map<String,Object> reorder(Identity who,CoffeeController.QueueInput input) {
        requireAdmin(who);
        return mutate(who,"queue",input.requestId(),input,()->{
            if(input.expectedQueueVersion()!=revision("queue_version")) throw fail(409,"Queue changed. Reload before reordering.");
            var ids=db.queryForList("SELECT order_id FROM coffee_queue ORDER BY order_id",String.class);
            db.queryForList("SELECT id FROM coffee_orders WHERE id IN (SELECT order_id FROM coffee_queue) ORDER BY id FOR UPDATE",String.class);
            if(ids.size()!=input.orderIds().size()||new HashSet<>(input.orderIds()).size()!=ids.size()||!new HashSet<>(ids).equals(new HashSet<>(input.orderIds()))) throw fail(409,"Supply each active queue order exactly once");
            for(int i=0;i<input.orderIds().size();i++) db.update("UPDATE coffee_queue SET rank=? WHERE order_id=?",i+1,input.orderIds().get(i));
            bumpQueue();return queue(who);
        });
    }
    public Map<String,Object> moveQueue(Identity who,CoffeeController.QueueMoveInput input) {
        requireAdmin(who);
        return mutate(who,"queue-move",input.requestId(),input,()->{
            if(input.expectedQueueVersion()!=revision("queue_version")) throw fail(409,"Queue changed. Reload before moving a ticket.");
            var ids=new ArrayList<>(db.queryForList("SELECT order_id FROM coffee_queue ORDER BY rank",String.class));
            if(!ids.remove(input.orderId())) throw fail(409,"Only active tickets can move");
            int position=input.beforeOrderId()==null?ids.size():ids.indexOf(input.beforeOrderId());
            if(position<0) throw fail(409,"Target ticket is not in the queue");
            ids.add(position,input.orderId());
            return reorder(who,new CoffeeController.QueueInput(input.expectedQueueVersion(),ids,input.requestId()));
        });
    }
    public Map<String,Object> saveMenu(Identity who,String id,CoffeeController.MenuItemInput input) {
        requireAdmin(who);
        if(input.name().isBlank()||!List.of("coffee","tea","treats").contains(input.category())) throw fail(400,"Invalid menu fields");
        if(id!=null&&input.expectedVersion()==null) throw fail(400,"Expected item version is required");
        return mutate(who,"menu:"+(id==null?"new":id),input.requestId(),input,()->{
            String key=id==null?UUID.randomUUID().toString():id;
            Map<String,Object> value=new LinkedHashMap<>();
            if(id!=null) {
                var found=db.query("SELECT * FROM coffee_menu WHERE id=? FOR UPDATE",this::menuRow,id);
                if(found.isEmpty()) throw fail(404,"Menu item not found");
                value.putAll(found.get(0));
                if(((Number)value.get("version")).longValue()!=input.expectedVersion()) throw fail(409,"Menu item changed. Refresh before saving.");
                if(Boolean.TRUE.equals(value.get("archived"))) throw fail(409,"Archived items cannot be edited");
            }
            value.putAll(Map.of("id",key,"name",input.name().strip(),"description",input.description(),"priceCents",input.priceCents(),
                "category",input.category(),"available",input.available(),"icon",value.getOrDefault("icon","latte"),"badge",value.getOrDefault("badge","")));
            value.remove("version");value.remove("archived");value.remove("catalogRevision");
            if(id==null) db.update("INSERT INTO coffee_menu(id,data) VALUES(?,?::jsonb)",key,encode(value));
            else db.update("UPDATE coffee_menu SET data=?::jsonb,version=version+1,updated_at=now() WHERE id=?",encode(value),id);
            catalogChanged();
            return db.queryForObject("SELECT * FROM coffee_menu WHERE id=?",this::menuRow,key);
        });
    }
    public Map<String,Object> archiveMenu(Identity who,String id,CoffeeController.VersionInput input) {
        requireAdmin(who);
        return mutate(who,"archive:"+id,input.requestId(),input,()->{
            var found=db.query("SELECT * FROM coffee_menu WHERE id=? FOR UPDATE",this::menuRow,id);
            if(found.isEmpty()) throw fail(404,"Menu item not found");
            var value=found.get(0);
            if(Boolean.TRUE.equals(value.get("archived"))) return value;
            if(((Number)value.get("version")).longValue()!=input.expectedVersion()) throw fail(409,"Menu item changed. Refresh before archiving.");
            db.update("UPDATE coffee_menu SET archived_at=now(),updated_at=now(),version=version+1 WHERE id=?",id);
            catalogChanged();return db.queryForObject("SELECT * FROM coffee_menu WHERE id=?",this::menuRow,id);
        });
    }
    private void catalogChanged() {
        db.update("UPDATE coffee_revisions SET catalog_revision=catalog_revision+1 WHERE id=1");
        event("*","menu.updated","catalog",revision("catalog_revision"),Map.of());
    }
    public Map<String,Object> analytics(Identity who,String start,String end) {
        requireAdmin(who);
        return new CoffeeAnalytics(db).snapshot(start,end);
    }
}
