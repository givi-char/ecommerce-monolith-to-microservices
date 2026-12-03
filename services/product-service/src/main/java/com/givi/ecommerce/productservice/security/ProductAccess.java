package com.givi.ecommerce.productservice.security;

import com.givi.ecommerce.productservice.dto.ProductRequest;
import com.givi.ecommerce.productservice.repository.ProductRepository;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

@Component("productAccess")
public class ProductAccess {
    private final ProductRepository products;
    public ProductAccess(ProductRepository products){this.products=products;}
    private boolean admin(Authentication auth){return auth!=null&&auth.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("ROLE_ADMIN"));}
    private Long seller(Authentication auth){
        return auth!=null&&auth.getPrincipal() instanceof AccountVerifier.Account account
                &&auth.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("ROLE_SELLER"))?account.id():null;
    }
    public boolean create(Authentication auth,ProductRequest request){
        Long id=seller(auth);return admin(auth)||id!=null&&id.equals(request.getSellerUserId());
    }
    public boolean delete(Authentication auth,Long productId){
        if(admin(auth))return true;
        Long id=seller(auth);return id!=null&&products.findById(productId).map(p->id.equals(p.getSellerUserId())).orElse(false);
    }
    public boolean update(Authentication auth,Long productId,ProductRequest request){return admin(auth)||create(auth,request)&&delete(auth,productId);}
}
