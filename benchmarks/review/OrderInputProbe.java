import com.givi.ecommerce.orderservice.controller.OrderController;
import com.givi.ecommerce.orderservice.dto.CreateOrderRequest;
import com.givi.ecommerce.orderservice.dto.CreateOrderItemRequest;
import com.givi.ecommerce.orderservice.security.OrderUserPrincipal;
import com.givi.ecommerce.orderservice.service.OrderService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import jakarta.validation.Validation;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;

// Executes the real controller/DTO validation with a non-persistent service stub.
class OrderInputProbe {
    public static void main(String[] args) {
        int[] acceptedSize = {0};
        var service = (OrderService) Proxy.newProxyInstance(OrderService.class.getClassLoader(),
                new Class<?>[]{OrderService.class}, (proxy, method, values) -> {
                    var pageable = (Pageable) values[1]; acceptedSize[0] = pageable.getPageSize();
                    return Page.empty(pageable);
                });
        var controller = new OrderController(service,null);
        var principal = new OrderUserPrincipal(1L,"audit@example.invalid");
        var authentication = new UsernamePasswordAuthenticationToken(principal,null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        var request = new CreateOrderRequest();
        request.setItems(Arrays.asList((CreateOrderItemRequest)null));
        try(var factory=Validation.buildDefaultValidatorFactory()) {
            try {
                var method=OrderController.class.getMethod("getOrdersByUserPaged",Long.class,int.class,int.class,OrderUserPrincipal.class,org.springframework.security.core.Authentication.class);
                var executable=factory.getValidator().forExecutables();
                int large=executable.validateParameters(controller,method,new Object[]{1L,0,Integer.MAX_VALUE,principal,authentication}).size();
                int negative=executable.validateParameters(controller,method,new Object[]{1L,-1,20,principal,authentication}).size();
                if(large==0||negative==0)throw new IllegalStateException("Pagination constraints are missing");
                System.out.println("oversized/negative page=validation rejected");
            } catch(NoSuchMethodException exception){throw new IllegalStateException(exception);}
            int violations=factory.getValidator().validate(request).size();
            System.out.println("nullOrderItemValidationViolations=" + violations);
            if(violations==0)throw new IllegalStateException("Null order item was not rejected");
        }
    }
}
