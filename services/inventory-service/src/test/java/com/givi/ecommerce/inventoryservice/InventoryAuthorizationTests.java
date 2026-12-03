package com.givi.ecommerce.inventoryservice;

import com.givi.ecommerce.inventoryservice.security.AccountVerifier;
import com.givi.ecommerce.inventoryservice.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.http.MediaType;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:inventory-security;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.username=sa","spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop","security.internal-key=unit-test-internal-key-at-least-thirty-two-bytes"})
class InventoryAuthorizationTests {
    @Autowired WebApplicationContext context;
    @MockitoBean AccountVerifier accounts;
    @MockitoBean InventoryService inventory;
    @MockitoBean InventoryProvisioner provisioner;
    MockMvc mvc;
    @BeforeEach void prepare(){
        mvc=MockMvcBuilders.webAppContextSetup(context).addFilters(context.getBean("springSecurityFilterChain",jakarta.servlet.Filter.class)).build();
        when(accounts.verify("Bearer user")).thenReturn(new AccountVerifier.Account(7L,"user@example.invalid",List.of("ROLE_USER")));
        when(accounts.verify("Bearer admin")).thenReturn(new AccountVerifier.Account(99L,"admin@example.invalid",List.of("ROLE_ADMIN")));
    }
    @Test void anonymousAndOrdinaryUsersCannotChangeStock() throws Exception {
        mvc.perform(put("/api/v1/inventory/1/increase").contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":1}")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/v1/inventory/1/increase").header("Authorization","Bearer user").contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":1}")).andExpect(status().isForbidden());
        verifyNoInteractions(inventory);
    }
    @Test void onlyAuthorizedInternalCallsOrAdministratorsCanInitializeAndUpdateStock() throws Exception {
        mvc.perform(post("/api/v1/inventory/1").header("X-Service-Key","forged")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/inventory/1").header("X-Service-Key","unit-test-internal-key-at-least-thirty-two-bytes")).andExpect(status().isOk());
        mvc.perform(put("/api/v1/inventory/1/increase").header("Authorization","Bearer admin").contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":1}")).andExpect(status().isOk());
        verify(provisioner,times(1)).provision(1L);verify(inventory,times(1)).increaseStock(eq(1L),any());
    }
}
