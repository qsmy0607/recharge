package cn.lkx.kami.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class PlatformStockOverview {
 private final JdbcTemplate db;
 public PlatformStockOverview(JdbcTemplate db){this.db=db;}
 public record PlanStock(int usdValue,long total,long used,long remaining,long unavailable){}
 public List<PlanStock> summary(){
  // EXISTS avoids counting a platform card more than once when it has several order records.
  String sql="SELECT usd_value,COUNT(*) AS total,SUM(CASE WHEN bucket='USED' THEN 1 ELSE 0 END) AS used_count,SUM(CASE WHEN bucket='AVAILABLE' THEN 1 ELSE 0 END) AS remaining FROM ("+
   "SELECT d.usd_value,CASE WHEN p.state='REDEEMED' OR p.manually_issued=TRUE "+
   "OR EXISTS(SELECT 1 FROM shop_orders o WHERE o.platform_card_id=p.id) "+
   "OR EXISTS(SELECT 1 FROM orders r WHERE r.card_hash=i.card_hash) "+
   "OR EXISTS(SELECT 1 FROM card_inventory_meta m WHERE m.inventory_id=i.id AND m.email_enc IS NOT NULL) THEN 'USED' "+
   "WHEN p.state='ACTIVE' AND p.manually_issued=FALSE AND NOT EXISTS(SELECT 1 FROM upstream_card_issues u WHERE u.inventory_id=i.id) "+
   "AND NOT EXISTS(SELECT 1 FROM card_inventory_meta m WHERE m.inventory_id=i.id AND m.deleted=TRUE) THEN 'AVAILABLE' ELSE 'UNAVAILABLE' END AS bucket "+
   "FROM platform_cards p JOIN card_inventory i ON i.id=p.inventory_id JOIN inventory_denominations d ON d.inventory_id=i.id WHERE p.state<>'REVOKED') stock GROUP BY usd_value";
  Map<Integer,PlanStock> totals=new HashMap<>();
  db.query(sql,rs->{int usd=rs.getInt("usd_value");long total=rs.getLong("total"),used=rs.getLong("used_count"),remaining=rs.getLong("remaining");totals.put(usd,new PlanStock(usd,total,used,remaining,total-used-remaining));});
  return List.of(20,100,200,500).stream().map(usd->totals.getOrDefault(usd,new PlanStock(usd,0,0,0,0))).toList();
 }
}
