import java.sql.*;

// Read-only diagnostics; credentials are supplied through the environment.
class InspectDatabase {
    public static void main(String[] args) throws Exception {
        try (var c = DriverManager.getConnection(System.getenv("DIAGNOSTIC_JDBC_URL"), "root", System.getenv("DIAGNOSTIC_DB_PASSWORD"));
             var s = c.createStatement()) {
            if(!"legacy".equals(System.getenv("SERVICE_DATABASE_LAYOUT"))){
                if(!java.util.Set.of("ecommerce","ecommerce_compose").contains(c.getCatalog()))throw new IllegalArgumentException("Unexpected diagnostic context");
                c.setCatalog(c.getCatalog()+"_product");
            }
            for (String sql : new String[] {
                    "SHOW VARIABLES WHERE Variable_name IN ('max_connections','innodb_buffer_pool_size','thread_cache_size')",
                    "SHOW GLOBAL STATUS WHERE Variable_name IN ('Threads_connected','Threads_running','Max_used_connections','Slow_queries')"}) {
                try (var r = s.executeQuery(sql)) {
                    while (r.next()) System.out.println(r.getString(1) + "=" + r.getString(2));
                }
            }
            long start = System.nanoTime();
            for (int i = 0; i < 50; i++) {
                c.setReadOnly(true); c.setAutoCommit(false);
                try (var r = s.executeQuery("SELECT id FROM products WHERE id=1")) { r.next(); }
                c.commit(); c.setAutoCommit(true); c.setReadOnly(false);
            }
            System.out.println("meanReadTransactionMs=" + (System.nanoTime() - start) / 50e6);
        }
    }
}
