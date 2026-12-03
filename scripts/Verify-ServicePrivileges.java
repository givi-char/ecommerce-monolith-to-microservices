import java.sql.*;
import java.util.*;

class VerifyServicePrivileges {
    public static void main(String[] args) throws Exception {
        if(!"legacy".equals(System.getenv("SERVICE_DATABASE_LAYOUT")))throw new IllegalStateException("Legacy shared-schema helper disabled; use ServiceDatabaseAdmin verify");
        var ownership=Map.of("product","products","inventory","inventory","user","users","order","orders");
        for(String name:List.of("product","inventory","user","order")){
            String password=System.getenv("SERVICE_DB_"+name.toUpperCase(Locale.ROOT)+"_PASSWORD");
            String url=System.getenv("DIAGNOSTIC_JDBC_URL");
            String prefix=url.contains("/ecommerce_compose?")?"ecommerce_compose_":"ecommerce_";
            try(var c=DriverManager.getConnection(url,prefix+name,password);var s=c.createStatement()){
                s.executeQuery("SELECT 1 FROM "+ownership.get(name)+" LIMIT 1").close();
                String forbidden=name.equals("user")?"orders":"users";
                try{s.executeQuery("SELECT 1 FROM "+forbidden+" LIMIT 1").close();throw new IllegalStateException("Cross-service access was not denied: "+name);}
                catch(SQLException e){if(e.getErrorCode()!=1142)throw e;}
                if(name.equals("product")){
                    try{s.executeUpdate("DELETE FROM categories WHERE 1=0");throw new IllegalStateException("Read-only taxonomy privilege was not enforced");}
                    catch(SQLException e){if(e.getErrorCode()!=1142)throw e;}
                }
                System.out.println(name+" database access boundary verified");
            }catch(SQLException e){System.err.println("Database privilege verification failed for "+name+"; SQL state="+e.getSQLState()+", code="+e.getErrorCode());System.exit(1);}
        }
    }
}
