package com.purrandpour;

import java.time.*;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Reports are replacements from one repeatable-read snapshot, never event counters. */
final class CoffeeAnalytics {
    private final JdbcTemplate db;
    CoffeeAnalytics(JdbcTemplate db) { this.db=db; }
    Map<String,Object> snapshot(String from,String to) {
        String configured=System.getenv("SHOP_TIMEZONE");
        if(configured==null||configured.isBlank()) throw CoffeeStore.fail(503,"Set SHOP_TIMEZONE to the actual shop's IANA timezone before using analytics.");
        final ZoneId zone;
        final LocalDate start,end;
        try {
            zone=ZoneId.of(configured);
            start=from==null?LocalDate.now(zone):LocalDate.parse(from);
            end=to==null?LocalDate.now(zone).plusDays(1):LocalDate.parse(to);
            if(!start.isBefore(end)) throw new IllegalArgumentException();
        } catch(Exception e) {throw CoffeeStore.fail(400,"Choose a valid timezone and start date before the exclusive end date");}
        var transaction=new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(db.getDataSource())));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        transaction.setReadOnly(true);
        return transaction.execute(t->{
            var a=Timestamp.from(start.atStartOfDay(zone).toInstant());var b=Timestamp.from(end.atStartOfDay(zone).toInstant());
            String cohort=" created_at>=? AND created_at<? ";
            String eligible=" AND practice=false AND payment_status='paid' AND status<>'cancelled' ";
            var result=new LinkedHashMap<String,Object>();
            result.put("period",Map.of("start",start.toString(),"end",end.toString()));
            result.put("timezone",zone.getId());result.put("generatedAt",Instant.now().toString());
            result.put("definitions","USD cents, original placement cohort; paid, non-practice, currently non-cancelled sales. Complete means ready, not collected. Operational sales are not a settlement/refund ledger. Legacy unknown attribution is retained; rankings are complete.");
            long count=db.queryForObject("SELECT count(*) FROM coffee_orders WHERE "+cohort+eligible,Long.class,a,b);
            result.put("eligibleOrders",count);
            result.put("orderVolume",db.queryForObject("SELECT count(*) FROM coffee_orders WHERE "+cohort+" AND practice=false",Long.class,a,b));
            result.put("excludedCount",db.queryForObject("SELECT count(*) FROM coffee_orders WHERE "+cohort,Long.class,a,b)-count);
            result.put("practiceCount",db.queryForObject("SELECT count(*) FROM coffee_orders WHERE "+cohort+" AND practice=true",Long.class,a,b));
            String sales=" FROM coffee_order_lines l JOIN coffee_orders o ON o.id=l.order_id WHERE o."+cohort+eligible;
            var totals=db.queryForMap("SELECT coalesce(sum(quantity),0) AS units,coalesce(sum(quantity::bigint*unit_price_cents),0) AS cents"+sales,a,b);
            result.put("unitsSold",totals.get("units"));result.put("grossItemSalesCents",totals.get("cents"));
            result.put("rankings",db.queryForList("""
                WITH sales AS (
                  SELECT coalesce(l.menu_item_id,'legacy-unknown') AS id,min(l.name) AS name,
                    min(l.category) AS category,sum(l.quantity) AS units,
                    sum(l.quantity::bigint*l.unit_price_cents) AS cents
                  FROM coffee_order_lines l JOIN coffee_orders o ON o.id=l.order_id
                  WHERE o.created_at>=? AND o.created_at<? AND o.practice=false AND o.payment_status='paid' AND o.status<>'cancelled'
                  GROUP BY coalesce(l.menu_item_id,'legacy-unknown'))
                SELECT coalesce(m.id,s.id) AS id,coalesce(m.data->>'name',CASE WHEN s.id='legacy-unknown' THEN 'Legacy unknown items' ELSE s.name END) AS name,
                  coalesce(m.data->>'category',s.category) AS category,coalesce(s.units,0) AS units,
                  coalesce(s.cents,0) AS "salesCents"
                FROM coffee_menu m FULL JOIN sales s ON m.id=s.id
                ORDER BY units DESC,name,id
                """,a,b));
            result.put("categoryTotals",db.queryForList("SELECT l.category AS id,l.category AS name,l.category,sum(quantity) AS units,sum(quantity::bigint*unit_price_cents) AS \"salesCents\""+sales+" GROUP BY l.category ORDER BY l.category",a,b));
            result.put("byHour",db.queryForList("""
                SELECT h::text AS label,count(o.id) AS orders FROM generate_series(0,23) h
                LEFT JOIN coffee_orders o ON extract(hour FROM o.created_at AT TIME ZONE ?)=h
                  AND o.created_at>=? AND o.created_at<? AND o.practice=false
                GROUP BY h ORDER BY h
                """,zone.getId(),a,b));
            result.put("byDay",db.queryForList("SELECT (created_at AT TIME ZONE ?)::date::text AS label,count(*) AS orders FROM coffee_orders WHERE "+cohort+" AND practice=false GROUP BY label ORDER BY label",zone.getId(),a,b));
            result.put("statusCounts",db.queryForList("SELECT status AS label,count(*) AS orders FROM coffee_orders WHERE "+cohort+" AND practice=false GROUP BY status ORDER BY status",a,b));
            return result;
        });
    }
}
