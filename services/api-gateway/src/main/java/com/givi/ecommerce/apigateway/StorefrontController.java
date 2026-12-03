package com.givi.ecommerce.apigateway;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class StorefrontController {
    @GetMapping(value={"/","/index.html","/products","/cart","/checkout","/login","/register","/orders"},produces=MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<Resource> index(){return resource("index.html",MediaType.TEXT_HTML);}
    @GetMapping(value="/shop.js",produces="application/javascript")
    public ResponseEntity<Resource> script(){return resource("shop.js",MediaType.parseMediaType("application/javascript"));}
    @GetMapping(value="/shop.css",produces="text/css")
    public ResponseEntity<Resource> styles(){return resource("shop.css",MediaType.parseMediaType("text/css"));}
    private ResponseEntity<Resource> resource(String name,MediaType type){return ResponseEntity.ok().cacheControl(CacheControl.noCache())
            .contentType(type).body(new ClassPathResource("static/"+name));}
}
