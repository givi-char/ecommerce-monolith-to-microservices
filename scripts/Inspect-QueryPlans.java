import java.sql.*;
class InspectQueryPlans {
    public static void main(String[] args) throws Exception {
        try(var c=DriverManager.getConnection(System.getenv("DIAGNOSTIC_JDBC_URL"),"root",System.getenv("DIAGNOSTIC_DB_PASSWORD"));var s=c.createStatement()) {
            String base=c.getCatalog();
            if(!java.util.Set.of("ecommerce","ecommerce_compose").contains(base))throw new IllegalArgumentException("Unexpected diagnostic context");
            boolean split=!"legacy".equals(System.getenv("SERVICE_DATABASE_LAYOUT"));
            String names=split?"'"+base+"_product','"+base+"_inventory','"+base+"_user','"+base+"_order'":"'"+base+"'";
            String users=split?base+"_user.users":"users",orders=split?base+"_order.orders":"orders",products=split?base+"_product.products":"products";
            for(String sql:new String[]{
                "SELECT TABLE_SCHEMA,TABLE_NAME,INDEX_NAME,GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) FROM information_schema.statistics WHERE TABLE_SCHEMA IN ("+names+") AND TABLE_NAME IN ('products','inventory','users','user_roles','orders','order_items') GROUP BY TABLE_SCHEMA,TABLE_NAME,INDEX_NAME",
                "SELECT 'users',count(*) FROM "+users+" UNION ALL SELECT 'orders',count(*) FROM "+orders+" UNION ALL SELECT 'products',count(*) FROM "+products,
                "SELECT SCHEMA_NAME,LEFT(DIGEST_TEXT,180),COUNT_STAR,ROUND(AVG_TIMER_WAIT/1000000000,2),ROUND(MAX_TIMER_WAIT/1000000000,2),SUM_ROWS_EXAMINED FROM performance_schema.events_statements_summary_by_digest WHERE SCHEMA_NAME IN ("+names+") AND LAST_SEEN>NOW()-INTERVAL 10 MINUTE ORDER BY SUM_TIMER_WAIT DESC LIMIT 12",
                "SELECT ID,DB,COMMAND,TIME,STATE FROM information_schema.processlist WHERE DB IN ("+names+") AND COMMAND<>'Sleep'"}) {
                try(var r=s.executeQuery(sql)) {
                    while(r.next()) { for(int i=1;i<=r.getMetaData().getColumnCount();i++)System.out.print(r.getString(i)+" | ");System.out.println(); }
                }
                System.out.println();
            }
        }
    }
}
