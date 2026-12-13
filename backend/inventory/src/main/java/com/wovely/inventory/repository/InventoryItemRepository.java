package com.wovely.inventory.repository;

import com.wovely.inventory.models.InventoryItem;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Optional;

@Repository
public interface InventoryItemRepository extends MongoRepository<InventoryItem, String> {

    /** The operations an item remembers (up to 500, see StockLedger) are never needed outside the ledger. */
    String NO_OPS = "{ 'recentOps': 0 }";

    @Query(value = "{ 'sellerId': ?0 }", fields = NO_OPS)
    List<InventoryItem> findBySellerId(String sellerId);
    
    @Query(value = "{ 'sellerId': ?0, 'isActive': ?1 }", fields = NO_OPS)
    List<InventoryItem> findBySellerIdAndIsActive(String sellerId, Boolean isActive);
    
    @Query(value = "{ 'sellerId': ?0, 'productId': ?1 }", fields = NO_OPS)
    Optional<InventoryItem> findBySellerIdAndProductId(String sellerId, String productId);
    
}
