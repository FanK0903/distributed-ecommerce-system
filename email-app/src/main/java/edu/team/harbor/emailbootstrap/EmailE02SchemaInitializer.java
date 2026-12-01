package edu.team.harbor.emailbootstrap;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.sql.*;
import java.util.*;
public final class EmailE02SchemaInitializer {
    public static void main(String[] args)throws Exception {
        try(var c=DriverManager.getConnection(System.getenv("DB_URL"),System.getenv("DB_USERNAME"),System.getenv("DB_PASSWORD"))){initialize(c,System.getenv("EMAIL_E02_INIT_CONFIRM"));}
    }
    public static void initialize(Connection c,String confirmation)throws SQLException {
        if(!Set.of("harbor_email","harbor_email_test","harbor_email_broker_test").contains(confirmation==null?"":confirmation) || !confirmation.equals(c.getCatalog()))throw new IllegalStateException("Exact Email database confirmation required.");
        Set<String> found=new HashSet<>();try(var rows=c.getMetaData().getTables(c.getCatalog(),"public","%",new String[]{"TABLE","VIEW","MATERIALIZED VIEW"})){while(rows.next())found.add(rows.getString("TABLE_NAME"));}
        if(found.equals(EmailSchemaInitializer.TABLES)){System.out.println("E02 audit table exists; no DDL executed.");return;}
        if(!found.equals(Set.of("email_notification","email_inbox","email_outbox","email_failure")))throw new IllegalStateException("Complete E01 schema required; unexpected or partial tables refused.");
        c.setAutoCommit(false);c.setSchema("public");
        try {new ResourceDatabasePopulator(new ClassPathResource("db/migration/email-e02.sql")).populate(c);c.commit();System.out.println("Email E02 audit table added; E01 data preserved.");}
        catch(RuntimeException|SQLException e){c.rollback();throw e;}
    }
}
