package com.givi.ecommerce.userservice.auth.service;

import com.givi.ecommerce.userservice.config.properties.SecurityProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;

@Service
public class LoginStateService {
    private final JdbcTemplate jdbc;
    private final SecurityProperties properties;
    public LoginStateService(JdbcTemplate jdbc,SecurityProperties properties){this.jdbc=jdbc;this.properties=properties;}
    @Transactional
    public void failed(Long id){
        var rows=jdbc.query("SELECT failed_login_attempts,locked_until,CURRENT_TIMESTAMP AS now_value FROM users WHERE id=? FOR UPDATE",(r,n)->{
            LocalDateTime now=r.getTimestamp("now_value").toLocalDateTime();
            var locked=r.getTimestamp("locked_until");
            int attempts=locked!=null&&!locked.toLocalDateTime().isAfter(now)?0:r.getInt("failed_login_attempts");
            int next=attempts==Integer.MAX_VALUE?attempts:attempts+1;
            LocalDateTime until=next>=properties.getMaxFailedAttempts()?now.plusMinutes(properties.getLockoutDurationMinutes()):null;
            return new Object[]{next,until};
        },id);
        if(!rows.isEmpty())jdbc.update("UPDATE users SET failed_login_attempts=?,locked_until=? WHERE id=?",rows.getFirst()[0],rows.getFirst()[1],id);
    }
    @Transactional
    public boolean succeeded(Long id){
        return jdbc.update("UPDATE users SET failed_login_attempts=0,locked_until=NULL WHERE id=? AND status='ACTIVE' AND (locked_until IS NULL OR locked_until<=CURRENT_TIMESTAMP)",id)==1;
    }
}
