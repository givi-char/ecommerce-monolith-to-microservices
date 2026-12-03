package com.givi.ecommerce.productservice;

import com.givi.ecommerce.productservice.common.Money;
import com.givi.ecommerce.productservice.dto.ProductRequest;
import com.givi.ecommerce.productservice.entity.*;
import com.givi.ecommerce.productservice.enums.*;
import com.givi.ecommerce.productservice.repository.*;
import com.givi.ecommerce.productservice.service.ProductService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import java.math.BigDecimal;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringBootTest
class CatalogPerformanceTests {
    @Autowired ProductService service;
    @Autowired ProductRepository products;
    @Autowired CategoryRepository categories;
    @Autowired BrandRepository brands;
    @Autowired CacheManager caches;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired JdbcTemplate jdbc;
    @Autowired InventoryProvisioningRepository outbox;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @MockitoSpyBean PlatformTransactionManager transactions;
    @MockitoSpyBean com.givi.ecommerce.productservice.service.CatalogPageReader catalogPages;
    private Long productId;
    private int extraProductSequence;

    @BeforeEach
    void seed() {
        extraProductSequence = 0;
        outbox.deleteAll();
        caches.getCacheNames().forEach(name -> caches.getCache(name).clear());
        products.deleteAll();
        categories.deleteAll();
        brands.deleteAll();
        for (int i = 0; i < 4; i++) {
            Category category = new Category();
            category.setName("Category " + i);
            category.setStatus(CategoryStatus.ACTIVE);
            category = categories.save(category);
            Brand brand = new Brand();
            brand.setName("Brand " + i);
            brand.setStatus(BrandStatus.ACTIVE);
            brand = brands.save(brand);
            Product product = new Product();
            product.setName("Product " + i);
            product.setSku("SKU-" + i);
            product.setPrice(new Money(new BigDecimal("10.00"), "USD"));
            product.setStatus(ProductStatus.ACTIVE);
            product.setCategory(category);
            product.setBrand(brand);
            productId = products.save(product).getId();
        }
    }

    private void addProducts(int count) {
        var template = products.findById(productId).orElseThrow();
        for (int i = 0; i < count; i++) {
            int sequence = extraProductSequence++;
            var product = new Product();
            product.setName("Extra product " + sequence);
            product.setSku("EXTRA-" + sequence);
            product.setDescription("Description " + sequence);
            product.setImageUrl("https://example.invalid/product-" + sequence + ".png");
            product.setSellerUserId(123L);
            product.setPrice(new Money(new BigDecimal("123.45"), "USD"));
            product.setStatus(ProductStatus.ACTIVE);
            product.setCategory(template.getCategory()); product.setBrand(template.getBrand());
            products.save(product);
        }
    }

    @Test
    void deepIdPagesPreserveEveryResponseFieldInBothDirectionsWithoutEntityHydration() {
        addProducts(36);
        for (var direction : org.springframework.data.domain.Sort.Direction.values()) {
            var ids = jdbc.queryForList("SELECT id FROM products ORDER BY id " + direction.name(), Long.class);
            var expected = ids.subList(30,35).stream().map(service::getFreshProductById).toList();
            var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics(); stats.clear();
            var page = service.getAllProducts(PageRequest.of(6,5,org.springframework.data.domain.Sort.by(direction,"id")));
            assertThat(page.getTotalElements()).isEqualTo(40);
            assertThat(page.getContent()).usingRecursiveFieldByFieldElementComparator().containsExactlyElementsOf(expected);
            assertThat(stats.getEntityLoadCount()).isZero();
            assertThat(stats.getPrepareStatementCount()).isZero();
        }
    }

    @Test
    void cachedDeepPagesReflectApplicationWritesAndTotals() {
        addProducts(36);
        var pageable = PageRequest.of(6,5,org.springframework.data.domain.Sort.by("id"));
        var first = service.getAllProducts(pageable).getContent().getFirst();
        var product = products.findById(first.getId()).orElseThrow();
        service.updateProduct(first.getId(), new ProductRequest(product.getName(), "Updated description",
                new Money(new BigDecimal("9876.50"), "USD"), product.getSku(), product.getImageUrl(),
                product.getStatus(), product.getCategory().getId(), product.getBrand().getId(), product.getSellerUserId()));
        addProducts(1);
        var refreshed = service.getAllProducts(pageable);
        assertThat(refreshed.getTotalElements()).isEqualTo(41);
        assertThat(refreshed.getContent().getFirst().getPrice().getAmount()).isEqualByComparingTo("9876.50");
        assertThat(refreshed.getContent().getFirst().getDescription()).isEqualTo("Updated description");
    }

    @Test
    void finalAndEmptyPagesRetainExactTotals() {
        addProducts(36);
        var last = service.getAllProducts(PageRequest.of(5,7,org.springframework.data.domain.Sort.by("id")));
        assertThat(last.getContent()).hasSize(5);
        assertThat(last.getTotalElements()).isEqualTo(40);
        var empty = service.getAllProducts(PageRequest.of(20,7,org.springframework.data.domain.Sort.by("id")));
        assertThat(empty.getContent()).isEmpty();
        assertThat(empty.getTotalElements()).isEqualTo(40);
    }

    @Test
    void otherCatalogSortsRetainTheRepositoryPath() {
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics(); stats.clear();
        var page = service.getAllProducts(PageRequest.of(0,2,org.springframework.data.domain.Sort.by("name").descending()));
        assertThat(page.getContent()).extracting(com.givi.ecommerce.productservice.dto.ProductResponse::getName)
                .containsExactly("Product 3","Product 2");
        assertThat(page.getTotalElements()).isEqualTo(4);
        assertThat(stats.getPrepareStatementCount()).isEqualTo(2);
    }

    @Test
    void pagedCatalogFetchesRelationshipsWithoutNPlusOneQueries() {
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        var page = service.getAllProducts(PageRequest.of(0, 2));
        assertThat(page.getTotalElements()).isEqualTo(4);
        assertThat(page.getContent()).allSatisfy(product -> {
            assertThat(product.getCategoryName()).isNotNull();
            assertThat(product.getBrandName()).isNotNull();
        });
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(2);
    }

    @Test
    void cachedReadsAvoidSqlButOrderReadsAlwaysUseCurrentDatabasePrice() {
        service.getProductById(productId);
        jdbc.update("update products set price_amount = ? where id = ?", new BigDecimal("25.00"), productId);
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        assertThat(service.getProductById(productId).getPrice().getAmount()).isEqualByComparingTo("10.00");
        assertThat(stats.getPrepareStatementCount()).isZero();
        assertThat(service.getFreshProductById(productId).getPrice().getAmount()).isEqualByComparingTo("25.00");
        // Fresh JDBC reads bypass the Hibernate statement counter, but the changed
        // value above proves the current database price was read without a cache.
        assertThat(stats.getPrepareStatementCount()).isZero();
    }

    @Test
    void standaloneCatalogReadsUseAutocommitWithoutAPhysicalTransaction() {
        org.mockito.stubbing.Answer<Object> autocommitRead = call -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
                assertThat(connection.getAutoCommit()).isTrue(); return null;
            });
            return call.callRealMethod();
        };
        doAnswer(autocommitRead).when(catalogPages).read(any(org.springframework.data.domain.Pageable.class));
        doAnswer(autocommitRead).when(catalogPages).readById(anyLong());
        assertThat(service.getAllProducts(PageRequest.of(6,1)).getTotalElements()).isEqualTo(4);
        assertThat(service.getFreshProductById(productId).getId()).isEqualTo(productId);
        verify(catalogPages).read(any(org.springframework.data.domain.Pageable.class));
        verify(catalogPages).readById(productId);
    }

    @Test
    void readsInsideAnExistingJpaTransactionKeepPendingWriteAndRollbackSemantics() {
        addProducts(36);
        var ids = jdbc.queryForList("SELECT id FROM products ORDER BY id",Long.class);
        Long id = ids.get(30);
        new org.springframework.transaction.support.TransactionTemplate(transactionManager).execute(status -> {
            var managed = products.findById(id).orElseThrow();
            managed.setPrice(new Money(new BigDecimal("456.78"),"USD"));
            assertThat(service.getFreshProductById(id).getPrice().getAmount()).isEqualByComparingTo("456.78");
            var page = service.getAllProducts(PageRequest.of(6,5,org.springframework.data.domain.Sort.by("id")));
            assertThat(page.getContent().getFirst().getPrice().getAmount()).isEqualByComparingTo("456.78");
            status.setRollbackOnly();return null;
        });
        verify(catalogPages,never()).read(any(org.springframework.data.domain.Pageable.class));
        verify(catalogPages,never()).readById(anyLong());
        assertThat(service.getFreshProductById(id).getPrice().getAmount()).isEqualByComparingTo("123.45");
    }

    @Test
    void cachedReadsDoNotAcquireDatabaseTransactions() {
        service.getProductById(productId);
        clearInvocations(transactions);
        for (int i = 0; i < 10; i++) {
            assertThat(service.getProductById(productId).getId()).isEqualTo(productId);
        }
        verify(transactions, never()).getTransaction(any());
    }

    @Test
    void committedProductUpdateInvalidatesCachedDetail() {
        var original = service.getProductById(productId);
        var pageable = PageRequest.of(0, 10);
        service.getAllProducts(pageable);
        ProductRequest request = new ProductRequest();
        request.setName("Updated product");
        request.setSku(original.getSku());
        request.setPrice(new Money(new BigDecimal("30.00"), "USD"));
        request.setStatus(ProductStatus.ACTIVE);
        request.setCategoryId(original.getCategoryId());
        request.setBrandId(original.getBrandId());
        service.updateProduct(productId, request);
        assertThat(service.getProductById(productId).getPrice().getAmount()).isEqualByComparingTo("30.00");
        assertThat(service.getAllProducts(pageable).getContent().stream().filter(p -> p.getId().equals(productId)).findFirst().orElseThrow().getPrice().getAmount())
                .isEqualByComparingTo("30.00");
    }

    @Test
    void popularPageCacheHitsDoNotBorrowSqlConnectionsOrStartTransactions() {
        var pageable = PageRequest.of(0, 2);
        service.getAllProducts(pageable);
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.clear(); clearInvocations(transactions);
        for (int i = 0; i < 10; i++) assertThat(service.getAllProducts(pageable).getTotalElements()).isEqualTo(4);
        assertThat(stats.getPrepareStatementCount()).isZero();
        verify(transactions, never()).getTransaction(any());
    }

    @Test
    void cachedPageSupportsTheProductionJavaSerializationFormat() throws Exception {
        var page = service.getAllProducts(PageRequest.of(0, 2));
        var bytes = new java.io.ByteArrayOutputStream();
        try (var output = new java.io.ObjectOutputStream(bytes)) { output.writeObject(page); }
        try (var input = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()))) {
            var restored = (org.springframework.data.domain.Page<?>) input.readObject();
            assertThat(restored.getTotalElements()).isEqualTo(4);
            assertThat(restored.getContent()).hasSize(2);
        }
    }

    @Test
    void productCreateAndDeleteRefreshTheCachedPageTotal() {
        var pageable = PageRequest.of(0, 2);
        assertThat(service.getAllProducts(pageable).getTotalElements()).isEqualTo(4);
        var original = service.getFreshProductById(productId);
        ProductRequest request = new ProductRequest();
        request.setName("Page cache fixture"); request.setSku("page-cache-fixture");
        request.setPrice(new Money(new BigDecimal("7.00"), "USD"));request.setStatus(ProductStatus.ACTIVE);
        request.setCategoryId(original.getCategoryId());request.setBrandId(original.getBrandId());
        var created = service.createProduct(request);
        assertThat(outbox.findById(created.getId())).isPresent();
        assertThat(service.getAllProducts(pageable).getTotalElements()).isEqualTo(5);
        service.deleteProduct(created.getId());
        assertThat(service.getAllProducts(pageable).getTotalElements()).isEqualTo(4);
    }

    @Test void productAndProvisioningJournalRollBackTogether(){
        var original=service.getFreshProductById(productId);var request=new ProductRequest();
        request.setName("Rollback fixture");request.setSku("rollback-fixture");request.setPrice(new Money(new BigDecimal("1.00"),"USD"));
        request.setStatus(ProductStatus.ACTIVE);request.setCategoryId(original.getCategoryId());request.setBrandId(original.getBrandId());
        new org.springframework.transaction.support.TransactionTemplate(transactionManager).execute(status->{service.createProduct(request);status.setRollbackOnly();return null;});
        assertThat(products.count()).isEqualTo(4);assertThat(outbox.count()).isZero();
    }
    @Test void failedProvisioningRemainsDurableAndRetriesOutsideSqlTransactions(){
        outbox.save(new InventoryProvisioning(productId));
        var client=mock(com.givi.ecommerce.productservice.client.InventoryClient.class);
        doAnswer(call->{assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();throw new IllegalStateException("inventory unavailable");})
                .doAnswer(call->{assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();return null;}).when(client).initialize(productId);
        var worker=new com.givi.ecommerce.productservice.service.InventoryProvisioningWorker(outbox,client,Runnable::run);
        worker.retry();assertThat(jdbc.queryForObject("SELECT state FROM product_inventory_outbox WHERE product_id=?",String.class,productId)).isEqualTo("PENDING");
        verify(client,times(1)).initialize(productId);
        outbox.defer(productId,java.time.LocalDateTime.now().minusSeconds(60));
        worker.retry();assertThat(jdbc.queryForObject("SELECT state FROM product_inventory_outbox WHERE product_id=?",String.class,productId)).isEqualTo("COMPLETED");
        verify(client,times(2)).initialize(productId);
    }
}
