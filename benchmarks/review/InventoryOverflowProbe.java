import com.givi.ecommerce.inventoryservice.entity.Inventory;
import com.givi.ecommerce.inventoryservice.repository.InventoryRepository;
import com.givi.ecommerce.inventoryservice.service.impl.InventoryServiceImpl;
import com.givi.ecommerce.inventoryservice.mapper.InventoryMapper;
import com.givi.ecommerce.inventoryservice.dto.request.UpdateStockRequest;
import java.lang.reflect.Proxy;
import java.util.Optional;

// In-memory diagnostic, no SQL and no running service mutations.
class InventoryOverflowProbe {
    public static void main(String[] args) {
        var stock = new Inventory(); stock.setId(1L); stock.setProductId(1L);
        stock.setQuantity(Integer.MAX_VALUE); stock.setVersion(0L);
        var repository = (InventoryRepository) Proxy.newProxyInstance(
                InventoryRepository.class.getClassLoader(), new Class<?>[]{InventoryRepository.class},
                (proxy, method, values) -> switch(method.getName()) {
                    case "findByProductIdForUpdate" -> Optional.of(stock);
                    case "save" -> values[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        var request = new UpdateStockRequest(); request.setQuantity(1);
        try{
            new InventoryServiceImpl(repository,new InventoryMapper()).increaseStock(1L,request);
            throw new IllegalStateException("Overflow was not rejected");
        }catch(org.springframework.web.server.ResponseStatusException expected){
            if(expected.getStatusCode().value()!=400||stock.getQuantity()!=Integer.MAX_VALUE)
                throw new IllegalStateException("Overflow changed stored stock");
            System.out.println("overflow=rejected with 400; quantity unchanged");
        }
    }
}
