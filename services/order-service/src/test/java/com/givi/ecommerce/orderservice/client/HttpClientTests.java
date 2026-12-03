package com.givi.ecommerce.orderservice.client;

import com.givi.ecommerce.orderservice.config.HttpClientConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;

class HttpClientTests {
    @Test
    void healthyRequestsReuseConnectionsButExpiredConnectionsAreRetired() throws Exception {
        var ports = new java.util.concurrent.CopyOnWriteArrayList<Integer>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            ports.add(exchange.getRemoteAddress().getPort());
            exchange.getRequestBody().readAllBytes();
            byte[] body = "ok".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body); exchange.close();
        }); server.start();
        var factory = new HttpClientConfig().serviceRequestFactory(200, 500, 100, 4, 2);
        try {
            var client = RestClient.builder().baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                    .requestFactory(factory).build();
            assertThat(client.get().uri("/").retrieve().body(String.class)).isEqualTo("ok");
            assertThat(client.post().uri("/").body("write").retrieve().body(String.class)).isEqualTo("ok");
            assertThat(ports).hasSize(2);
            assertThat(ports.get(0)).isEqualTo(ports.get(1));
            // Keep using the connection so the 2-second idle eviction cannot
            // substitute for the 5-second maximum-age guarantee.
            for (int i = 0; i < 7; i++) {
                Thread.sleep(800);
                assertThat(client.get().uri("/").retrieve().body(String.class)).isEqualTo("ok");
            }
            assertThat(ports).hasSize(9);
            assertThat(ports.getLast()).isNotEqualTo(ports.getFirst());
        } finally { factory.destroy(); server.stop(0); }
    }
    @Test
    void idempotentReservationRetriesWithTheSameOperationKey() throws Exception {
        AtomicInteger calls=new AtomicInteger();
        AtomicReference<String> key=new AtomicReference<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            String current=exchange.getRequestHeaders().getFirst("Idempotency-Key");
            if(key.get()==null)key.set(current);
            assertThat(current).isEqualTo(key.get());
            exchange.getRequestBody().readAllBytes();
            if(calls.incrementAndGet()==1)exchange.sendResponseHeaders(503,-1);
            else {
                byte[] body="{\"productId\":1,\"quantity\":98}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);
            }
            exchange.close();
        });server.start();
        var factory=new HttpClientConfig().serviceRequestFactory(200,500,100,4,2);
        try {
            var client=new InventoryClient("http://127.0.0.1:"+server.getAddress().getPort(),RestClient.builder(),factory);
            assertThat(client.reserveStock(1L,2,"unique-operation").getQuantity()).isEqualTo(98);
            assertThat(calls).hasValue(2);assertThat(key.get()).isEqualTo("unique-operation");
        } finally { factory.destroy();server.stop(0); }
    }
    @Test
    void inventoryMutationIsNotRetriedAfterServerError() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        var factory = new HttpClientConfig().serviceRequestFactory(200, 500, 100, 4, 2);
        try {
            var client = new InventoryClient("http://127.0.0.1:" + server.getAddress().getPort(), RestClient.builder(), factory);
            assertThatThrownBy(() -> client.reduceStock(1L, 2))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            ex -> assertThat(ex.getStatusCode().value()).isEqualTo(502));
            assertThat(calls).hasValue(1);
        } finally { factory.destroy(); server.stop(0); }
    }

    @Test
    void slowInventoryResponseHasBoundedWait() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try { Thread.sleep(600); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        server.start();
        var factory = new HttpClientConfig().serviceRequestFactory(200, 80, 100, 4, 2);
        try {
            var client = new InventoryClient("http://127.0.0.1:" + server.getAddress().getPort(), RestClient.builder(), factory);
            long started = System.nanoTime();
            assertThatThrownBy(() -> client.reduceStock(1L, 2))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            ex -> assertThat(ex.getStatusCode().value()).isEqualTo(503));
            assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(2000);
        } finally { factory.destroy(); server.stop(0); }
    }

    @Test
    void ordersExplicitlyBypassCatalogCache() throws Exception {
        AtomicReference<String> query = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            query.set(exchange.getRequestURI().getQuery());
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        var factory = new HttpClientConfig().serviceRequestFactory(200, 500, 100, 4, 2);
        try {
            var client = new ProductClient("http://127.0.0.1:" + server.getAddress().getPort(), RestClient.builder(), factory);
            assertThatThrownBy(() -> client.getProductById(1L)).isInstanceOf(ResponseStatusException.class);
            assertThat(query.get()).isEqualTo("fresh=true");
        } finally { factory.destroy(); server.stop(0); }
    }
}
