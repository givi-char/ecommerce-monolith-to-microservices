import java.sql.*;

// Only operates on IDs whose marker is verified inside the same transaction.
class BenchmarkFixture {

    private static Connection openConnection() throws SQLException {
        var properties = new java.util.Properties();
        properties.setProperty("user", "root");
        properties.setProperty("password", System.getenv("DIAGNOSTIC_DB_PASSWORD"));
        // A suspended machine or stale port-forward must not hang fixture
        // cleanup indefinitely. A socket failure closes/rolls back the session;
        // the caller must retain cleanup=false until a guarded retry succeeds.
        properties.setProperty("connectTimeout", "5000");
        properties.setProperty("socketTimeout", "15000");
        properties.setProperty("tcpKeepAlive", "true");
        return DriverManager.getConnection(System.getenv("DIAGNOSTIC_JDBC_URL"), properties);
    }

    private static Connection serviceConnection(Connection raw) throws Exception {
        if("legacy".equals(System.getenv("SERVICE_DATABASE_LAYOUT")))return raw;
        String source=raw.getCatalog();
        if(!java.util.Set.of("ecommerce","ecommerce_compose").contains(source))throw new IllegalArgumentException("Unexpected fixture database context");
        var properties=new java.util.Properties();
        try(var reader=java.nio.file.Files.newBufferedReader(java.nio.file.Path.of("database/service-databases.properties"))){properties.load(reader);}
        var schemas=new java.util.LinkedHashMap<String,String>();
        for(String service:properties.getProperty("services").split(","))for(String table:properties.getProperty(service+".tables").split(",")){
            if(!table.matches("[a-z_]+"))throw new IllegalArgumentException("Unsafe ownership identifier");
            schemas.put(table,source+"_"+service);
        }
        String tick=Character.toString(96);
        var pattern=java.util.regex.Pattern.compile("(?<![\\w."+tick+"])("+String.join("|",schemas.keySet())+")(?![\\w"+tick+"])");
        java.util.function.UnaryOperator<String> qualify=sql->{
            var matcher=pattern.matcher(sql);var out=new StringBuffer();
            while(matcher.find())matcher.appendReplacement(out,java.util.regex.Matcher.quoteReplacement(schemas.get(matcher.group())+"."+matcher.group()));
            matcher.appendTail(out);return out.toString();
        };
        return (Connection)java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
            Object[] parameters=args==null?null:args.clone();
            if(method.getName().equals("prepareStatement")&&parameters!=null&&parameters[0] instanceof String sql)parameters[0]=qualify.apply(sql);
            try{
                Object result=method.invoke(raw,parameters);
                if(method.getName().equals("createStatement")){
                    Statement statement=(Statement)result;
                    return java.lang.reflect.Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class<?>[]{Statement.class},(p,m,a)->{
                        Object[] rewritten=a==null?null:a.clone();
                        if(rewritten!=null&&rewritten.length>0&&rewritten[0] instanceof String sql)rewritten[0]=qualify.apply(sql);
                        try{return m.invoke(statement,rewritten);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
                    });
                }
                return result;
            }catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
        });
    }

    private static String markedUser(Connection c,long user) throws Exception {
        try(var q=c.prepareStatement("SELECT email FROM users WHERE id=? FOR UPDATE")){
            q.setLong(1,user);try(var r=q.executeQuery()){
                if(!r.next())return null;
                String email=r.getString(1);
                if(!email.startsWith("loadtest+")||!email.endsWith("@example.invalid"))throw new IllegalArgumentException("Unmarked user");
                return email;
            }
        }
    }
    private static void cleanUser(Connection c,long user) throws Exception {
        String email=markedUser(c,user);if(email==null)return;
        try(var q=c.prepareStatement("DELETE FROM refresh_tokens WHERE username=? OR user_id=?")){q.setString(1,email);q.setLong(2,user);q.executeUpdate();}
        for(String sql:new String[]{"DELETE FROM checkout_requests WHERE user_id=?",
                "DELETE oi FROM order_items oi JOIN orders o ON oi.order_id=o.id WHERE o.user_id=?",
                "DELETE FROM orders WHERE user_id=?","DELETE FROM user_roles WHERE user_id=?","DELETE FROM users WHERE id=?"}){
            try(var q=c.prepareStatement(sql)){q.setLong(1,user);q.executeUpdate();}
        }
    }
    public static void main(String[] args) throws Exception {
        long product = Long.parseLong(args[1]);
        try (var c = serviceConnection(openConnection())) {
            c.setAutoCommit(false);
            try {
                if(args[0].equals("clean-user-email")){
                    String email=args[2];
                    if(!email.startsWith("loadtest+")||!email.endsWith("@example.invalid"))throw new IllegalArgumentException("Unmarked user");
                    Long id=null;
                    try(var q=c.prepareStatement("SELECT id FROM users WHERE email=? FOR UPDATE")){
                        q.setString(1,email);try(var r=q.executeQuery()){if(r.next())id=r.getLong(1);}
                    }
                    if(id!=null)cleanUser(c,id);
                    c.commit();System.out.println("Fixture email cleanup completed");return;
                }
                if(args[0].equals("authorize-user")||args[0].equals("authorize-seller")||args[0].equals("clean-user")){
                    String email=markedUser(c,product);
                    if(args[0].equals("clean-user"))cleanUser(c,product);
                    else {
                        if(email==null)throw new IllegalArgumentException("Fixture user missing");
                        String role=args[0].equals("authorize-user")?"ROLE_ADMIN":"ROLE_SELLER";
                        try(var q=c.prepareStatement("INSERT INTO user_roles(user_id,role) SELECT ?,? WHERE NOT EXISTS (SELECT 1 FROM user_roles WHERE user_id=? AND role=?)")){
                            q.setLong(1,product);q.setString(2,role);q.setLong(3,product);q.setString(4,role);q.executeUpdate();
                        }
                    }
                    c.commit();System.out.println("Fixture user operation completed");return;
                }
                try (var q = c.prepareStatement("SELECT sku FROM products WHERE id=? FOR UPDATE")) {
                    q.setLong(1, product);
                    try (var r = q.executeQuery()) {
                        if (!r.next() || !r.getString(1).startsWith("loadtest-")) throw new IllegalArgumentException("Unmarked product");
                    }
                }
                if (args[0].equals("seed")) {
                    try (var q = c.prepareStatement("INSERT INTO inventory(product_id,quantity,version,created_at,updated_at) VALUES (?,100000,0,NOW(),NOW()) ON DUPLICATE KEY UPDATE quantity=100000,version=version+1")) {
                        q.setLong(1, product); q.executeUpdate();
                    }
                } else if (args[0].equals("recover")) {
                    String operation=java.util.UUID.fromString(args[2]).toString();
                    try (var q=c.prepareStatement("INSERT INTO order_stock_operations(operation_id,saga_id,product_id,quantity,state) VALUES (?,?,?,3,'CANCEL_PENDING')")) {
                        q.setString(1,operation);q.setString(2,java.util.UUID.randomUUID().toString());q.setLong(3,product);q.executeUpdate();
                    }
                } else if (args[0].equals("clean")) {
                    for (int i = 2; i < args.length; i++) {
                        long user = Long.parseLong(args[i]);
                        cleanUser(c,user);
                    }
                    for (String sql : new String[]{"DELETE FROM inventory_operations WHERE product_id=?", "DELETE FROM order_stock_operations WHERE product_id=?", "DELETE FROM product_inventory_outbox WHERE product_id=?", "DELETE FROM inventory WHERE product_id=?", "DELETE FROM products WHERE id=?"}) {
                        try (var q = c.prepareStatement(sql)) { q.setLong(1,product); q.executeUpdate(); }
                    }
                } else throw new IllegalArgumentException("Expected seed or clean");
                c.commit();
                System.out.println("Fixture " + args[0] + " completed");
            } catch (Exception e) { c.rollback(); throw e; }
        }
    }
}
