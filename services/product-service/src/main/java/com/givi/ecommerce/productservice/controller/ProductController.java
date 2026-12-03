package com.givi.ecommerce.productservice.controller;

import com.givi.ecommerce.productservice.dto.InventoryResponse;
import com.givi.ecommerce.productservice.dto.ProductRequest;
import com.givi.ecommerce.productservice.dto.ProductResponse;
import com.givi.ecommerce.productservice.service.ProductService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/products")
public class ProductController {

    private final ProductService productService;

    public ProductController(ProductService productService) {
        this.productService = productService;
    }

    @GetMapping({"","/paged","/filter"})
    public ResponseEntity<Page<ProductResponse>> getProductsPaged(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(defaultValue = "id,asc") String sort,
            @RequestParam(defaultValue = "") @jakarta.validation.constraints.Size(max=100) String q,
            @RequestParam(defaultValue = "") @jakarta.validation.constraints.Size(max=100) String name) {

        String[] order=sort.split(",",-1);
        if(order[0].equals("priceAmount"))order[0]="price.amount";
        if(order.length>2||!java.util.Set.of("id","name","createdAt","price.amount").contains(order[0])
                ||order.length==2&&!java.util.Set.of("asc","desc").contains(order[1].toLowerCase(java.util.Locale.ROOT)))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,"Unsupported sort");
        Pageable pageable = PageRequest.of(page,size,org.springframework.data.domain.Sort.by(
                order.length==2?org.springframework.data.domain.Sort.Direction.fromString(order[1]):org.springframework.data.domain.Sort.Direction.ASC,order[0]));

        String search=q.isBlank()?name:q;
        return ResponseEntity.ok(
                search.isBlank()?productService.getAllProducts(pageable):productService.searchProducts(search.trim(),pageable)
        );
    }

    @GetMapping("/{id}")
    public ResponseEntity<ProductResponse> getProductById(
            @PathVariable Long id,
            @RequestParam(defaultValue = "false") boolean fresh
    ) {

        return ResponseEntity.ok(
                fresh ? productService.getFreshProductById(id) : productService.getProductById(id)
        );
    }

    @GetMapping("/{id}/inventory")
    public ResponseEntity<InventoryResponse> getProductInventory(
            @PathVariable Long id
    ) {

        return ResponseEntity.ok(
                productService.getInventoryByProductId(id)
        );
    }

    @PostMapping
    @org.springframework.security.access.prepost.PreAuthorize("@productAccess.create(authentication,#request)")
    public ResponseEntity<ProductResponse> createProduct(
            @Valid @RequestBody ProductRequest request
    ) {

        ProductResponse createdProduct =
                productService.createProduct(request);

        return ResponseEntity.ok(createdProduct);
    }

    @PutMapping("/{id}")
    @org.springframework.security.access.prepost.PreAuthorize("@productAccess.update(authentication,#id,#request)")
    public ResponseEntity<ProductResponse> updateProduct(
            @PathVariable Long id,
            @Valid @RequestBody ProductRequest request
    ) {

        ProductResponse updatedProduct =
                productService.updateProduct(id, request);

        return ResponseEntity.ok(updatedProduct);
    }

    @DeleteMapping("/{id}")
    @org.springframework.security.access.prepost.PreAuthorize("@productAccess.delete(authentication,#id)")
    public ResponseEntity<Void> deleteProduct(
            @PathVariable Long id
    ) {

        productService.deleteProduct(id);

        return ResponseEntity.noContent().build();
    }
}
