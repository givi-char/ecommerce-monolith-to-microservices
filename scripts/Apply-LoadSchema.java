import java.sql.*;
import java.nio.file.*;
class ApplyLoadSchema {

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

    public static void main(String[] args) throws Exception {
        String sql=Files.readString(Path.of("database/load-resilience.sql")).replaceAll("(?m)^--.*$", "");
        try(var c=serviceConnection(DriverManager.getConnection(System.getenv("DIAGNOSTIC_JDBC_URL"),"root",System.getenv("DIAGNOSTIC_DB_PASSWORD")));var s=c.createStatement()) {
            String userSchema="legacy".equals(System.getenv("SERVICE_DATABASE_LAYOUT"))?c.getCatalog():c.getCatalog()+"_user";
            // Never treat an empty database as a migrated ecommerce schema.
            try(var r=s.executeQuery("SELECT id FROM products LIMIT 1")) { }
            for(String statement:sql.split(";")) if(!statement.isBlank()) s.execute(statement);
            boolean tokenAccountColumn=false;
            try(var columns=c.getMetaData().getColumns(userSchema,null,"refresh_tokens","user_id")) { tokenAccountColumn=columns.next(); }
            if(!tokenAccountColumn)s.execute("ALTER TABLE refresh_tokens ADD COLUMN user_id BIGINT NULL");
            boolean unique=false;
            boolean oldIndex=false;
            try(var indexes=c.getMetaData().getIndexInfo(userSchema,null,"refresh_tokens",false,false)) {
                while(indexes.next()) if(indexes.getShort("ORDINAL_POSITION")==1 && "username".equalsIgnoreCase(indexes.getString("COLUMN_NAME"))) {
                    if(!indexes.getBoolean("NON_UNIQUE"))unique=true;
                    if("idx_refresh_username".equals(indexes.getString("INDEX_NAME")))oldIndex=true;
                }
            }
            if(!unique) {
                // Preserve the newest token, matching the existing single-active
                // refresh-token contract, before enforcing that invariant.
                s.executeUpdate("DELETE older FROM refresh_tokens older JOIN refresh_tokens newer ON older.username=newer.username AND older.id<newer.id");
                s.execute("CREATE UNIQUE INDEX uk_refresh_username ON refresh_tokens(username)");
            }
            if(oldIndex)s.execute("DROP INDEX idx_refresh_username ON refresh_tokens");
        }
        System.out.println("Additive stock operation schema ready");
    }
}
