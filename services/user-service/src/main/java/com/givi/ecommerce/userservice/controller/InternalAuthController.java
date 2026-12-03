package com.givi.ecommerce.userservice.controller;

import com.givi.ecommerce.userservice.security.userdetails.CustomUserDetails;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

@RestController
public class InternalAuthController {
    private final String key;
    public InternalAuthController(@Value("${security.internal-key:}") String key) { this.key=key; }
    public record Account(Long id,String email,List<String> roles) {}
    @GetMapping("/internal/auth/introspect")
    public Account introspect(@RequestHeader(value="X-Service-Key",required=false) String supplied,
            @AuthenticationPrincipal CustomUserDetails principal) {
        if(key.length()<32||supplied==null||!MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8)))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Internal authentication required");
        if(principal==null)throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        var user=principal.getUser();
        return new Account(user.getId(),user.getEmail(),user.getRoles().stream().map(Enum::name).toList());
    }
}
