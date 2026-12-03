package com.givi.ecommerce.productservice;

import com.givi.ecommerce.productservice.entity.Product;
import com.givi.ecommerce.productservice.repository.ProductRepository;
import com.givi.ecommerce.productservice.security.AccountVerifier;
import com.givi.ecommerce.productservice.service.ProductService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.http.MediaType;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"security.internal-key=unit-test-internal-key-at-least-thirty-two-bytes"})
class ProductAuthorizationTests {
    @Autowired WebApplicationContext context;
    @MockitoBean AccountVerifier accounts;
    @MockitoBean ProductService products;
    @MockitoBean ProductRepository repository;
    MockMvc mvc;
    @BeforeEach void prepare(){
        mvc=MockMvcBuilders.webAppContextSetup(context).addFilters(context.getBean("springSecurityFilterChain",jakarta.servlet.Filter.class)).build();
        when(accounts.verify("Bearer user")).thenReturn(new AccountVerifier.Account(7L,"user@example.invalid",List.of("ROLE_USER")));
        when(accounts.verify("Bearer seller")).thenReturn(new AccountVerifier.Account(42L,"seller@example.invalid",List.of("ROLE_SELLER")));
        when(accounts.verify("Bearer admin")).thenReturn(new AccountVerifier.Account(99L,"admin@example.invalid",List.of("ROLE_ADMIN")));
        var product=new Product();product.setId(1L);product.setSellerUserId(42L);when(repository.findById(1L)).thenReturn(Optional.of(product));
    }
    private String body(long owner){return "{\"name\":\"Fixture\",\"sku\":\"fixture\",\"price\":{\"amount\":1,\"currency\":\"USD\"},\"status\":\"ACTIVE\",\"categoryId\":1,\"brandId\":1,\"sellerUserId\":"+owner+"}";}
    @Test void anonymousAndOrdinaryUsersCannotMutateProducts() throws Exception {
        mvc.perform(post("/api/v1/products").contentType(MediaType.APPLICATION_JSON).content(body(42))).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/v1/products/1").header("Authorization","Bearer user")).andExpect(status().isForbidden());
        verifyNoInteractions(products);
    }
    @Test void sellersCanWriteOnlyTheirOwnProductsAndCannotTransferOwnership() throws Exception {
        mvc.perform(put("/api/v1/products/1").header("Authorization","Bearer seller").contentType(MediaType.APPLICATION_JSON).content(body(42))).andExpect(status().isOk());
        mvc.perform(put("/api/v1/products/1").header("Authorization","Bearer seller").contentType(MediaType.APPLICATION_JSON).content(body(99))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/products").header("Authorization","Bearer seller").contentType(MediaType.APPLICATION_JSON).content(body(99))).andExpect(status().isForbidden());
        verify(products,times(1)).updateProduct(eq(1L),any());verify(products,never()).createProduct(any());
    }
    @Test void administratorsCanManageProducts() throws Exception {
        mvc.perform(post("/api/v1/products").header("Authorization","Bearer admin").contentType(MediaType.APPLICATION_JSON).content(body(42))).andExpect(status().isOk());
        mvc.perform(delete("/api/v1/products/1").header("Authorization","Bearer admin")).andExpect(status().isNoContent());
    }
    @Test void publicReadsValidateBoundsAndRejectForgedInternalKeys() throws Exception {
        mvc.perform(get("/api/v1/products/paged").param("size","2147483647")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/products/paged").param("page","-1")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/products/paged").param("sort","passwordHash,asc")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/products/1").header("X-Service-Key","forged")).andExpect(status().isUnauthorized());
    }
    @Test void legacyFilterSearchAndPriceAliasReachTheSearchService() throws Exception {
        when(products.searchProducts(eq("Functional test fixture"),any())).thenReturn(org.springframework.data.domain.Page.empty());
        mvc.perform(get("/api/v1/products/filter").param("name","Functional test fixture")
                .param("size","20").param("sort","priceAmount,asc")).andExpect(status().isOk());
        verify(products).searchProducts(eq("Functional test fixture"),argThat(page->
                page.getPageSize()==20 && page.getSort().getOrderFor("price.amount")!=null
                        && page.getSort().getOrderFor("price.amount").isAscending()));
    }
}
