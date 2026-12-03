import java.sql.*;
import java.util.*;

class ProvisionServiceUsers {
    public static void main(String[] args) throws Exception {
        if(!"legacy".equals(System.getenv("SERVICE_DATABASE_LAYOUT")))throw new IllegalStateException("Legacy shared-schema helper disabled; use ServiceDatabaseAdmin");
        Map<String,List<String>> tables=new LinkedHashMap<>();
        tables.put("product",List.of("products","categories","brands","product_inventory_outbox"));
        tables.put("inventory",List.of("inventory","inventory_operations"));
        tables.put("user",List.of("users","user_roles","addresses","refresh_tokens"));
        tables.put("order",List.of("orders","order_items","order_stock_operations","checkout_requests"));
        try(var c=DriverManager.getConnection(System.getenv("DIAGNOSTIC_JDBC_URL"),"root",System.getenv("DIAGNOSTIC_DB_PASSWORD"))){
            String schema=c.getCatalog();
            if(!Set.of("ecommerce","ecommerce_compose").contains(schema))throw new IllegalArgumentException("Unexpected target schema");
            for(var entry:tables.entrySet()){
                String account=(schema.equals("ecommerce_compose")?"ecommerce_compose_":"ecommerce_")+entry.getKey();
                String password=System.getenv("SERVICE_DB_"+entry.getKey().toUpperCase(Locale.ROOT)+"_PASSWORD");
                if(password==null||!password.matches("[A-Za-z0-9+/=]{40,100}"))throw new IllegalArgumentException("Generated database credential missing");
                try(var s=c.prepareStatement("CREATE USER IF NOT EXISTS '"+account+"'@'%' IDENTIFIED BY ?")){s.setString(1,password);s.execute();}
                try(var s=c.prepareStatement("ALTER USER '"+account+"'@'%' IDENTIFIED BY ?")){s.setString(1,password);s.execute();}
                for(String table:entry.getValue())try(var s=c.createStatement()){
                    // All names are fixed above, never caller-controlled SQL identifiers.
                    String grants=entry.getKey().equals("product")&&(table.equals("categories")||table.equals("brands"))
                            ?"SELECT":"SELECT,INSERT,UPDATE,DELETE";
                    s.execute("GRANT "+grants+" ON `"+schema+"`.`"+table+"` TO '"+account+"'@'%'");
                }
            }
        } catch(SQLException exception){
            System.err.println("Service account provisioning failed; SQL state="+exception.getSQLState()+", code="+exception.getErrorCode());
            System.exit(1);
        }
        System.out.println("Table-scoped service database accounts are configured");
    }
}
