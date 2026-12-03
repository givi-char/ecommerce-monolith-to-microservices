package com.givi.ecommerce.productservice.service.impl;

import com.givi.ecommerce.productservice.client.InventoryClient;
import com.givi.ecommerce.productservice.dto.InventoryResponse;
import com.givi.ecommerce.productservice.dto.ProductRequest;
import com.givi.ecommerce.productservice.dto.ProductResponse;
import com.givi.ecommerce.productservice.entity.Brand;
import com.givi.ecommerce.productservice.entity.Category;
import com.givi.ecommerce.productservice.entity.Product;
import com.givi.ecommerce.productservice.exception.DuplicateResourceException;
import com.givi.ecommerce.productservice.exception.ResourceNotFoundException;
import com.givi.ecommerce.productservice.mapper.ProductMapper;
import com.givi.ecommerce.productservice.repository.BrandRepository;
import com.givi.ecommerce.productservice.repository.CategoryRepository;
import com.givi.ecommerce.productservice.repository.ProductRepository;
import com.givi.ecommerce.productservice.service.ProductService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;

@Service
@Transactional
public class ProductServiceImpl implements ProductService {
    @Override @Transactional(readOnly=true)
    public Page<ProductResponse> searchProducts(String query,Pageable pageable){return productRepository.search(query,pageable).map(productMapper::toResponse);}

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final BrandRepository brandRepository;
    private final ProductMapper productMapper;
    private final InventoryClient inventoryClient;
    private final com.givi.ecommerce.productservice.repository.InventoryProvisioningRepository outbox;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final com.givi.ecommerce.productservice.service.CatalogPageReader catalogPages;

    public ProductServiceImpl(
            ProductRepository productRepository,
            CategoryRepository categoryRepository,
            BrandRepository brandRepository,
            ProductMapper productMapper,
            InventoryClient inventoryClient,
            com.givi.ecommerce.productservice.repository.InventoryProvisioningRepository outbox,
            org.springframework.context.ApplicationEventPublisher events,
            com.givi.ecommerce.productservice.service.CatalogPageReader catalogPages
    ) {
        this.productRepository = productRepository;
        this.categoryRepository = categoryRepository;
        this.brandRepository = brandRepository;
        this.productMapper = productMapper;
        this.inventoryClient = inventoryClient;
        this.outbox = outbox;
        this.events = events;
        this.catalogPages = catalogPages;
    }

    @Override
    @Transactional(readOnly = true, propagation = org.springframework.transaction.annotation.Propagation.SUPPORTS)
    @Cacheable(cacheNames = "productPages", key = "#pageable.toString()",
            condition = "#pageable.isPaged() && #pageable.pageNumber < 1000 && #pageable.pageSize <= 100", sync = true)
    public Page<ProductResponse> getAllProducts(Pageable pageable) {
        if (catalogPages.supports(pageable) && !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            return catalogPages.read(pageable);
        return productRepository.findAll(pageable)
                .map(productMapper::toResponse);
    }

    @Override
    @Transactional(readOnly = true, propagation = org.springframework.transaction.annotation.Propagation.SUPPORTS)
    @Cacheable(cacheNames = "products", key = "#id", sync = true)
    public ProductResponse getProductById(Long id) {

        return getFreshProductById(id);
    }

    @Override
    @Transactional(readOnly = true, propagation = org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public ProductResponse getFreshProductById(Long id) {

        // Existing callers inside a physical JPA transaction retain managed-entity
        // and pending-write semantics. Standalone reads need only one statement.
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            return catalogPages.readById(id).orElseThrow(() -> new ResourceNotFoundException("Product not found with id: " + id));

        Product product = productRepository.findById(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Product not found with id: " + id
                        )
                );

        return productMapper.toResponse(product);
    }

    @Override
    @CacheEvict(cacheNames = "productPages", allEntries = true)
    public ProductResponse createProduct(ProductRequest request) {

        if (productRepository.existsBySku(request.getSku())) {
            throw new DuplicateResourceException(
                    "Product with SKU " + request.getSku() + " already exists"
            );
        }

        Category category = categoryRepository.findById(request.getCategoryId())
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Category not found with id: " + request.getCategoryId()
                        )
                );

        Brand brand = brandRepository.findById(request.getBrandId())
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Brand not found with id: " + request.getBrandId()
                        )
                );

        Product product = productMapper.toEntity(
                request,
                category,
                brand
        );

        Product savedProduct = productRepository.save(product);
        outbox.save(new com.givi.ecommerce.productservice.entity.InventoryProvisioning(savedProduct.getId()));
        events.publishEvent(new com.givi.ecommerce.productservice.service.InventoryProvisioningWorker.Requested(savedProduct.getId()));

        return productMapper.toResponse(savedProduct);
    }

    @Override
    @Caching(evict = {@CacheEvict(cacheNames = "products", key = "#id"),
            @CacheEvict(cacheNames = "productPages", allEntries = true)})
    public ProductResponse updateProduct(Long id, ProductRequest request) {

        Product product = productRepository.findForUpdate(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Product not found with id: " + id
                        )
                );

        assertOwner(product,request.getSellerUserId());
        if (!product.getSku().equals(request.getSku())
                && productRepository.existsBySku(request.getSku())) {

            throw new DuplicateResourceException(
                    "Product with SKU " + request.getSku() + " already exists"
            );
        }

        Category category = categoryRepository.findById(request.getCategoryId())
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Category not found with id: " + request.getCategoryId()
                        )
                );

        Brand brand = brandRepository.findById(request.getBrandId())
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Brand not found with id: " + request.getBrandId()
                        )
                );

        product.setName(request.getName());
        product.setDescription(request.getDescription());
        product.setPrice(request.getPrice());
        product.setSku(request.getSku());
        product.setImageUrl(request.getImageUrl());
        product.setStatus(request.getStatus());
        product.setCategory(category);
        product.setBrand(brand);
        product.setSellerUserId(request.getSellerUserId());

        Product updatedProduct = productRepository.save(product);

        return productMapper.toResponse(updatedProduct);
    }

    @Override
    @Caching(evict = {@CacheEvict(cacheNames = "products", key = "#id"),
            @CacheEvict(cacheNames = "productPages", allEntries = true)})
    public void deleteProduct(Long id) {

        Product product = productRepository.findForUpdate(id)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Product not found with id: " + id
                        )
                );

        assertOwner(product,product.getSellerUserId());
        outbox.deleteById(id);
        productRepository.delete(product);
    }

    private void assertOwner(Product product,Long requestedOwner){
        var auth=org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        // Controller authorization is the entry boundary; recheck a seller's
        // ownership after locking so a concurrent transfer cannot bypass it.
        if(auth!=null&&auth.getPrincipal() instanceof com.givi.ecommerce.productservice.security.AccountVerifier.Account account
                &&auth.getAuthorities().stream().noneMatch(a->"ROLE_ADMIN".equals(a.getAuthority()))
                &&(!account.id().equals(product.getSellerUserId())||!account.id().equals(requestedOwner)))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,"Product ownership changed");
    }

    @Override
    @Transactional(readOnly = true)
    public InventoryResponse getInventoryByProductId(Long productId) {

        if (!productRepository.existsById(productId)) {
            throw new ResourceNotFoundException("Product not found with id: " + productId);
        }

        return inventoryClient.getInventoryByProductId(productId);
    }
}
