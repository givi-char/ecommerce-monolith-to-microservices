import java.sql.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

// Administration only: runtime services never load this class or root credentials.
class ServiceDatabaseAdmin {
    static final String PROJECT="ecommerce-backend";
    static final String META="service_database_metadata";
    static final String SNAPSHOTS="service_database_snapshot";
    final Connection connection;
    final String source,prefix;
    final boolean testScope;
    final Map<String,List<String>> ownership=new LinkedHashMap<>();
    final Map<String,String> owner=new LinkedHashMap<>();
    final Set<String> createdAccounts=new HashSet<>();
    ServiceDatabaseAdmin(Connection c,String source) throws Exception {this(c,source,false);}
    ServiceDatabaseAdmin(Connection c,String source,boolean testScope) throws Exception {
        connection=c;this.source=source;
        this.testScope=testScope;
        if(!Set.of("ecommerce","ecommerce_compose").contains(source)&&!(testScope&&source.matches("ecommerce_split_test_[a-f0-9]{12}")))throw new IllegalArgumentException("Unexpected migration source");
        prefix=source+"_";
        execute("SET SESSION information_schema_stats_expiry=0");
        var properties=new Properties();
        try(var reader=Files.newBufferedReader(Path.of("database/service-databases.properties"))){properties.load(reader);}
        for(String service:properties.getProperty("services").split(",")){
            var tables=List.of(properties.getProperty(service+".tables").split(","));
            ownership.put(service,tables);
            for(String table:tables){id(table);if(owner.put(table,service)!=null)throw new IllegalStateException("Duplicate table owner");}
        }
    }
    static String id(String name){if(!name.matches("[A-Za-z0-9_]{1,64}"))throw new IllegalArgumentException("Unsafe SQL identifier");return "`"+name+"`";}
    String database(String service){return prefix+service;}
    String account(String service){return (testScope?"es_"+source.substring(source.length()-12)+"_":prefix)+service+"_svc";}
    String credential(String service){return testScope?System.getProperty("ecommerce.test.password."+service):System.getenv("SERVICE_DB_"+service.toUpperCase(Locale.ROOT)+"_PASSWORD");}
    String table(String db,String table){return id(db)+"."+id(table);}
    void execute(String sql)throws SQLException{try(var s=connection.createStatement()){s.execute(sql);}}
    String scalar(String sql)throws SQLException{try(var s=connection.createStatement();var r=s.executeQuery(sql)){if(!r.next())return null;return r.getString(1);}}
    boolean exists(String db,String table)throws SQLException{
        try(var q=connection.prepareStatement("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=? AND table_name=?")){
            q.setString(1,db);q.setString(2,table);try(var r=q.executeQuery()){r.next();return r.getInt(1)==1;}
        }
    }
    String state(String service)throws Exception{
        String db=database(service);
        if(!exists(db,META))return null;
        try(var s=connection.createStatement();var r=s.executeQuery("SELECT project_name,service_name,source_schema,state FROM "+table(db,META)+" WHERE id=1")){
            if(!r.next()||!PROJECT.equals(r.getString(1))||!service.equals(r.getString(2))||!source.equals(r.getString(3)))throw new IllegalStateException("Unmanaged database metadata: "+db);
            return r.getString(4);
        }
    }
    long rows(String db,String name)throws SQLException{return Long.parseLong(scalar("SELECT COUNT(*) FROM "+table(db,name)));}
    String checksum(String db,String name)throws SQLException{
        try(var s=connection.createStatement();var r=s.executeQuery("CHECKSUM TABLE "+table(db,name)+" EXTENDED")){
            r.next();String value=r.getString(2);if(value==null)throw new IllegalStateException("Table checksum unavailable: "+name);return value;
        }
    }
    void inspect()throws Exception{
        for(var entry:ownership.entrySet())for(String name:entry.getValue()){
            if(!exists(source,name))throw new IllegalStateException("Missing source table: "+name);
            System.out.println(entry.getKey()+" owns "+name+"; rows="+rows(source,name));
        }
        try(var q=connection.prepareStatement("SELECT table_name FROM information_schema.tables WHERE table_schema=? AND table_type='BASE TABLE' ORDER BY table_name")){
            q.setString(1,source);try(var r=q.executeQuery()){while(r.next())if(!owner.containsKey(r.getString(1)))System.out.println("Legacy-only table retained: "+r.getString(1));}
        }
    }
    void prepare()throws Exception{
        if(!testScope&&!"1".equals(System.getenv("SERVICE_DATABASE_MAINTENANCE")))throw new IllegalStateException("Use the controlled cutover script; source applications must be quiesced");
        if(!"1".equals(scalar("SELECT GET_LOCK('ecommerce_service_database_migration',10)")))throw new IllegalStateException("Another migration is running");
        try{
            long active=0;
            for(String service:ownership.keySet())if("ACTIVE".equals(state(service)))active++;
            if(active>0){if(active!=ownership.size())throw new IllegalStateException("Partial active layout; refusing to overwrite data");verifyStructure();System.out.println("Active service databases retained; no source data recopied");return;}
            for(String name:owner.keySet())if(!exists(source,name))throw new IllegalStateException("Missing source table: "+name);
            // Triggers/events need a separately reviewed migration. Never run them in a copy.
            try(var q=connection.prepareStatement("SELECT (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=?)+(SELECT COUNT(*) FROM information_schema.events WHERE event_schema=?)")){
                q.setString(1,source);q.setString(2,source);try(var r=q.executeQuery()){r.next();if(r.getInt(1)!=0)throw new IllegalStateException("Active source triggers/events are not supported");}
            }
            for(String service:ownership.keySet()){
                String db=database(service),state=state(service);
                if(state==null){
                    try(var q=connection.prepareStatement("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name=?")){
                        q.setString(1,db);try(var r=q.executeQuery()){r.next();if(r.getInt(1)!=0)throw new IllegalStateException("Existing unowned database: "+db);}
                    }
                    execute("CREATE DATABASE "+id(db)+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
                    execute("CREATE TABLE "+table(db,META)+" (id INT PRIMARY KEY,project_name VARCHAR(80) NOT NULL,service_name VARCHAR(30) NOT NULL,source_schema VARCHAR(64) NOT NULL,state VARCHAR(20) NOT NULL,initialized_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
                    try(var q=connection.prepareStatement("INSERT INTO "+table(db,META)+"(id,project_name,service_name,source_schema,state) VALUES(1,?,?,?,'PREPARING')")){
                        q.setString(1,PROJECT);q.setString(2,service);q.setString(3,source);q.executeUpdate();
                    }
                    execute("CREATE TABLE "+table(db,SNAPSHOTS)+" (table_name VARCHAR(64) PRIMARY KEY,source_rows BIGINT NOT NULL,source_checksum VARCHAR(30) NOT NULL)");
                }else if(!Set.of("PREPARING","READY").contains(state))throw new IllegalStateException("Unexpected migration state: "+db);
                // Only never-active, positively owned prepared copies may be reset.
                execute("UPDATE "+table(db,META)+" SET state='PREPARING' WHERE id=1");
                execute("CREATE TABLE IF NOT EXISTS "+table(db,SNAPSHOTS)+" (table_name VARCHAR(64) PRIMARY KEY,source_rows BIGINT NOT NULL,source_checksum VARCHAR(30) NOT NULL)");
                execute("SET FOREIGN_KEY_CHECKS=0");
                try{for(String name:ownership.get(service))execute("DROP TABLE IF EXISTS "+table(db,name));}
                finally{execute("SET FOREIGN_KEY_CHECKS=1");}
                execute("DELETE FROM "+table(db,SNAPSHOTS));
            }
            for(var entry:ownership.entrySet())for(String name:entry.getValue()){
                String db=database(entry.getKey());
                execute("CREATE TABLE "+table(db,name)+" LIKE "+table(source,name));
                var copyColumns=new ArrayList<String>();
                try(var q=connection.prepareStatement("SELECT column_name FROM information_schema.columns WHERE table_schema=? AND table_name=? AND COALESCE(generation_expression,'')='' ORDER BY ordinal_position")){
                    q.setString(1,source);q.setString(2,name);try(var r=q.executeQuery()){while(r.next())copyColumns.add(id(r.getString(1)));}
                }
                String columns=String.join(",",copyColumns);
                execute("INSERT INTO "+table(db,name)+" ("+columns+") SELECT "+columns+" FROM "+table(source,name));
                String next;
                try(var q=connection.prepareStatement("SELECT AUTO_INCREMENT FROM information_schema.tables WHERE table_schema=? AND table_name=?")){
                    q.setString(1,source);q.setString(2,name);try(var r=q.executeQuery()){r.next();next=r.getString(1);}
                }
                if(next!=null){if(!next.matches("[0-9]+"))throw new IllegalStateException("Invalid identity counter");execute("ALTER TABLE "+table(db,name)+" AUTO_INCREMENT="+next);}
                long count=rows(source,name);String digest=checksum(source,name);
                if(rows(db,name)!=count||!digest.equals(checksum(db,name)))throw new IllegalStateException("Copied data differs: "+name);
                try(var q=connection.prepareStatement("INSERT INTO "+table(db,SNAPSHOTS)+" VALUES(?,?,?)")){q.setString(1,name);q.setLong(2,count);q.setString(3,digest);q.executeUpdate();}
                System.out.println("Copied and checksummed "+name+" -> "+db+" ("+count+" rows)");
            }
            copyLocalForeignKeys();verifyStructure();
            connection.setAutoCommit(false);
            try{for(String service:ownership.keySet())execute("UPDATE "+table(database(service),META)+" SET state='READY' WHERE id=1");connection.commit();}
            catch(Exception e){connection.rollback();throw e;}finally{connection.setAutoCommit(true);}
            System.out.println("All four service databases copied and verified; public cutover is not yet activated");
        }finally{scalar("SELECT RELEASE_LOCK('ecommerce_service_database_migration')");}
    }
    void copyLocalForeignKeys()throws Exception{
        String sql="SELECT k.TABLE_NAME,k.CONSTRAINT_NAME,k.COLUMN_NAME,k.REFERENCED_TABLE_SCHEMA,k.REFERENCED_TABLE_NAME,k.REFERENCED_COLUMN_NAME,r.UPDATE_RULE,r.DELETE_RULE FROM information_schema.key_column_usage k JOIN information_schema.referential_constraints r ON r.CONSTRAINT_SCHEMA=k.CONSTRAINT_SCHEMA AND r.TABLE_NAME=k.TABLE_NAME AND r.CONSTRAINT_NAME=k.CONSTRAINT_NAME WHERE k.TABLE_SCHEMA=? AND k.REFERENCED_TABLE_NAME IS NOT NULL ORDER BY k.TABLE_NAME,k.CONSTRAINT_NAME,k.ORDINAL_POSITION";
        var constraints=new LinkedHashMap<String,List<String[]>>();
        try(var q=connection.prepareStatement(sql)){q.setString(1,source);try(var r=q.executeQuery()){while(r.next()){String[] row=new String[8];for(int i=0;i<8;i++)row[i]=r.getString(i+1);if(owner.containsKey(row[0]))constraints.computeIfAbsent(row[0]+":"+row[1],x->new ArrayList<>()).add(row);}}}
        for(var rows:constraints.values()){
            var fk=rows.get(0);String service=owner.get(fk[0]);
            if(!source.equals(fk[3])||!service.equals(owner.get(fk[4]))){System.out.println("Cross-service FK replaced by API ownership: "+fk[0]+" -> "+fk[4]);continue;}
            if(!Set.of("RESTRICT","CASCADE","SET NULL","NO ACTION").contains(fk[6])||!Set.of("RESTRICT","CASCADE","SET NULL","NO ACTION").contains(fk[7]))throw new IllegalStateException("Unsupported FK action");
            String columns=String.join(",",rows.stream().map(r->id(r[2])).toList()),referenced=String.join(",",rows.stream().map(r->id(r[5])).toList());
            execute("ALTER TABLE "+table(database(service),fk[0])+" ADD CONSTRAINT "+id(fk[1])+" FOREIGN KEY ("+columns+") REFERENCES "+table(database(service),fk[4])+" ("+referenced+") ON UPDATE "+fk[6]+" ON DELETE "+fk[7]);
        }
    }
    void verifyStructure()throws Exception{
        for(var entry:ownership.entrySet()){
            String db=database(entry.getKey());if(state(entry.getKey())==null)throw new IllegalStateException("Missing database ownership metadata");
            for(String name:entry.getValue())if(!exists(db,name))throw new IllegalStateException("Missing service table: "+name);
            try(var q=connection.prepareStatement("SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema=? AND referenced_table_schema IS NOT NULL AND referenced_table_schema<>?")){
                q.setString(1,db);q.setString(2,db);try(var r=q.executeQuery()){r.next();if(r.getInt(1)!=0)throw new IllegalStateException("Cross-database FK: "+db);}
            }
        }
    }
    String urlFor(String db){return System.getenv("DIAGNOSTIC_JDBC_URL").replaceFirst("(?<=/)[A-Za-z0-9_]+(?=\\?|$)",db);}
    void provision()throws Exception{
        verifyStructure();
        for(var entry:ownership.entrySet()){
            String service=entry.getKey(),db=database(service),user=account(service);
            String password=credential(service);
            if(password==null||!password.matches("[A-Za-z0-9+/=]{40,100}"))throw new IllegalArgumentException("Service credential missing");
            String marker=null;
            try(var q=connection.prepareStatement("SELECT JSON_UNQUOTE(JSON_EXTRACT(ATTRIBUTE,'$.project')) FROM information_schema.user_attributes WHERE USER=? AND HOST='%'")){
                q.setString(1,user);try(var r=q.executeQuery()){if(r.next())marker=Objects.toString(r.getString(1),"UNMANAGED");}
            }
            if(marker==null){
                try(var q=connection.prepareStatement("CREATE USER '"+user+"'@'%' IDENTIFIED BY ? ATTRIBUTE '{\"project\":\"ecommerce-backend\"}'")){q.setString(1,password);q.execute();}
                createdAccounts.add(user);
            }else if(!PROJECT.equals(marker))throw new IllegalStateException("Existing unowned service account: "+user);
            // Verify credentials rather than resetting passwords on every deploy.
            try(var ignored=DriverManager.getConnection(urlFor(db),user,password)){}
            catch(SQLException e){if(e.getErrorCode()!=1044)throw e; /* newly created account needs its first table grants */}
            for(String name:entry.getValue()){
                String rights=service.equals("product")&&Set.of("categories","brands").contains(name)?"SELECT":"SELECT,INSERT,UPDATE,DELETE";
                execute("GRANT "+rights+" ON "+table(db,name)+" TO '"+user+"'@'%'");
            }
            System.out.println("Own-database account configured: "+service);
        }
    }
    void verifyPrivileges()throws Exception{
        verifyStructure();
        for(var entry:ownership.entrySet()){
            String service=entry.getKey();
            try(var c=DriverManager.getConnection(urlFor(database(service)),account(service),credential(service));var s=c.createStatement()){
                for(String name:entry.getValue())s.executeQuery("SELECT 1 FROM "+id(name)+" LIMIT 1").close();
                for(var other:ownership.entrySet())if(!other.getKey().equals(service))denied(s,"SELECT 1 FROM "+table(database(other.getKey()),other.getValue().get(0))+" LIMIT 1");
                denied(s,"SELECT 1 FROM "+table(source,entry.getValue().get(0))+" LIMIT 1");
                if(service.equals("product"))denied(s,"DELETE FROM categories WHERE 1=0");
            }
            System.out.println("Verified isolated database access: "+service);
        }
    }
    void report()throws Exception{
        verifyStructure();
        for(var entry:ownership.entrySet()){
            String service=entry.getKey(),db=database(service);long total=0;boolean sourceUnchanged=true;
            for(String name:entry.getValue()){
                total+=rows(db,name);
                try(var q=connection.prepareStatement("SELECT source_rows,source_checksum FROM "+table(db,SNAPSHOTS)+" WHERE table_name=?")){
                    q.setString(1,name);try(var r=q.executeQuery()){
                        if(!r.next()||r.getLong(1)!=rows(source,name)||!r.getString(2).equals(checksum(source,name)))sourceUnchanged=false;
                    }
                }
            }
            System.out.println("DATABASE service="+service+" database="+db+" user="+account(service)+" state="+state(service)+" domainTables="+entry.getValue().size()+" domainRows="+total+" sourceArchiveUnchanged="+sourceUnchanged);
        }
    }
    static void denied(Statement s,String sql)throws Exception{
        try{s.execute(sql);throw new IllegalStateException("Unexpected cross-database or mutation privilege");}
        catch(SQLException e){if(!Set.of(1142,1044).contains(e.getErrorCode()))throw e;}
    }
    void activate()throws Exception{
        if(!testScope&&!"1".equals(System.getenv("SERVICE_DATABASE_MAINTENANCE")))throw new IllegalStateException("Activation requires a controlled cutover");
        verifyStructure();
        if(!"1".equals(scalar("SELECT GET_LOCK('ecommerce_service_database_migration',10)")))throw new IllegalStateException("Another migration is running");
        connection.setAutoCommit(false);
        try{
            for(String service:ownership.keySet()){
                String state=state(service);if(!Set.of("READY","ACTIVE").contains(state))throw new IllegalStateException("Database not ready for cutover");
                execute("UPDATE "+table(database(service),META)+" SET state='ACTIVE' WHERE id=1");
            }
            connection.commit();
        }catch(Exception e){connection.rollback();throw e;}finally{connection.setAutoCommit(true);scalar("SELECT RELEASE_LOCK('ecommerce_service_database_migration')");}
        System.out.println("Isolated database layout activated; future preparation will not overwrite service data");
    }
    static void selfTest(Connection c)throws Exception{
        String source="ecommerce_split_test_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        var test=new ServiceDatabaseAdmin(c,source,true);
        test.execute("CREATE DATABASE "+id(source));
        try{
            for(String name:test.owner.keySet()){
                test.execute("CREATE TABLE "+test.table(source,name)+" (id BIGINT PRIMARY KEY AUTO_INCREMENT) ENGINE=InnoDB");
                test.execute("INSERT INTO "+test.table(source,name)+" VALUES (1)");
            }
            test.execute("ALTER TABLE "+test.table(source,"products")+" ADD category_id BIGINT NULL, ADD CONSTRAINT test_product_category FOREIGN KEY(category_id) REFERENCES "+test.table(source,"categories")+"(id)");
            test.execute("UPDATE "+test.table(source,"products")+" SET category_id=1");
            test.execute("ALTER TABLE "+test.table(source,"products")+" ADD amount INT NOT NULL DEFAULT 5, ADD doubled INT GENERATED ALWAYS AS(amount*2) STORED");
            test.execute("ALTER TABLE "+test.table(source,"inventory")+" ADD product_id BIGINT NULL, ADD CONSTRAINT test_inventory_product FOREIGN KEY(product_id) REFERENCES "+test.table(source,"products")+"(id)");
            test.execute("UPDATE "+test.table(source,"inventory")+" SET product_id=1");
            test.execute("ALTER TABLE "+test.table(source,"users")+" AUTO_INCREMENT=500");
            String protectedDb=test.database("product");
            test.execute("CREATE DATABASE "+id(protectedDb));
            try{
                test.execute("CREATE TABLE "+test.table(protectedDb,"sentinel")+"(id INT PRIMARY KEY)");test.execute("INSERT INTO "+test.table(protectedDb,"sentinel")+" VALUES(1)");
                boolean refused=false;
                try{test.prepare();}catch(IllegalStateException e){refused=e.getMessage().equals("Existing unowned database: "+protectedDb);}
                if(!refused||test.rows(protectedDb,"sentinel")!=1)throw new IllegalStateException("Unowned database protection failed");
            }finally{test.execute("DROP DATABASE "+id(protectedDb));}
            test.prepare();
            for(String service:test.ownership.keySet()){
                byte[] bytes=new byte[48];new java.security.SecureRandom().nextBytes(bytes);
                System.setProperty("ecommerce.test.password."+service,Base64.getEncoder().encodeToString(bytes));
            }
            test.provision();test.provision();test.verifyPrivileges();
            String local=test.scalar("SELECT COUNT(*) FROM information_schema.referential_constraints WHERE constraint_schema='"+test.database("product")+"'");
            if(!"1".equals(local))throw new IllegalStateException("Local FK not preserved");
            if(!"500".equals(test.scalar("SELECT AUTO_INCREMENT FROM information_schema.tables WHERE table_schema='"+test.database("user")+"' AND table_name='users'")))throw new IllegalStateException("Identity counter changed");
            test.activate();test.execute("INSERT INTO "+test.table(test.database("product"),"products")+"(id) VALUES(2)");test.prepare();
            if(test.rows(test.database("product"),"products")!=2||test.rows(source,"products")!=1)throw new IllegalStateException("Active data was overwritten or source changed");
            System.out.println("PASS: actual MySQL copy/checksums, local/cross-service FKs, identity counters, least privileges, repeated provisioning and active-data preservation");
        }finally{
            for(String service:test.ownership.keySet()){
                String state=test.state(service);
                if(state!=null)test.execute("DROP DATABASE "+id(test.database(service)));
                if(test.createdAccounts.contains(test.account(service)))test.execute("DROP USER '"+test.account(service)+"'@'%'");
                System.clearProperty("ecommerce.test.password."+service);
            }
            test.execute("DROP DATABASE "+id(source));
        }
        System.out.println("Temporary migration test databases/accounts cleaned");
    }
    public static void main(String[] args)throws Exception{
        try(var c=DriverManager.getConnection(System.getenv("DIAGNOSTIC_JDBC_URL"),"root",System.getenv("DIAGNOSTIC_DB_PASSWORD"))){
            if(args[0].equals("test")){selfTest(c);return;}
            var admin=new ServiceDatabaseAdmin(c,c.getCatalog());
            switch(args[0]){
                case "inspect"->admin.inspect();case "prepare"->admin.prepare();case "provision"->admin.provision();case "verify"->admin.verifyPrivileges();case "activate"->admin.activate();case "check"->admin.verifyStructure();
                case "check-active"->{admin.verifyStructure();for(String service:admin.ownership.keySet())if(!"ACTIVE".equals(admin.state(service)))throw new IllegalStateException("Run the controlled service-database cutover first");}
                case "report"->admin.report();
                case "status"->{int active=0;for(String service:admin.ownership.keySet())if("ACTIVE".equals(admin.state(service)))active++;System.out.println("LAYOUT "+(active==4?"ACTIVE":active==0?"UNACTIVATED":"PARTIAL_ACTIVE"));}
                default->throw new IllegalArgumentException("Unknown database operation");
            }
        }catch(SQLException e){System.err.println("Database operation failed; SQL state="+e.getSQLState()+", code="+e.getErrorCode());System.exit(1);}
    }
}
