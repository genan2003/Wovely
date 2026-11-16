import { Injectable, signal, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import { InventoryItem, InventoryDashboard, InventoryResponse } from '../models/inventory.model';
import { ManualOrderRequest, ManualOrderResponse } from '../models/manual-order.model';
import { Order, UpdateOrderRequest } from '../models/order.model';
import { Product } from '../models/product.model';
import { environment } from '../../environments/environment';
import { toRefs } from '../models/media.model';

const PRODUCTS_API = environment.apiUrl + '/products';
const SELLER_API = environment.apiUrl + '/seller';

@Injectable({ providedIn: 'root' })
export class InventoryService {
    private http = inject(HttpClient);

    // Signals for reactive state
    inventoryItems = signal<InventoryItem[]>([]);
    loading = signal<boolean>(false);
    error = signal<string | null>(null);
    dashboard = signal<InventoryDashboard | null>(null);

    /**
     * Get all inventory items for a seller (visual, SKU-free interface).
     * Now fetches from products service which stores stock quantities.
     */
    getInventory(sellerId: string): Observable<InventoryResponse> {
        this.loading.set(true);
        this.error.set(null);
        return this.http.get<InventoryResponse>(`${PRODUCTS_API}/seller/${sellerId}`);
    }

    /**
     * Get inventory dashboard summary.
     */
    getDashboard(sellerId: string): Observable<InventoryDashboard> {
        return this.http.get<InventoryDashboard>(`${PRODUCTS_API}/seller/${sellerId}/dashboard`);
    }

    /**
     * Get low stock alerts.
     */
    getLowStockItems(sellerId: string): Observable<{ items: InventoryItem[]; alertType: string }> {
        return this.http.get<{ items: InventoryItem[]; alertType: string }>(
            `${PRODUCTS_API}/seller/${sellerId}/low-stock`
        );
    }

    /**
     * Get out of stock items.
     */
    getOutOfStockItems(sellerId: string): Observable<{ items: InventoryItem[]; alertType: string }> {
        return this.http.get<{ items: InventoryItem[]; alertType: string }>(
            `${PRODUCTS_API}/seller/${sellerId}/out-of-stock`
        );
    }

    /**
     * Get a specific inventory item by product ID.
     */
    getInventoryItem(sellerId: string, productId: string): Observable<InventoryItem> {
        return this.http.get<InventoryItem>(`${PRODUCTS_API}/seller/${sellerId}/product/${productId}`);
    }

    /**
     * Update stock quantity for a product.
     */
    updateStock(sellerId: string, productId: string, quantity: number): Observable<InventoryItem> {
        return this.http.put<InventoryItem>(`${PRODUCTS_API}/seller/${sellerId}/product/${productId}/stock`, {
            quantity
        });
    }

    /**
     * Restock a product (add to existing stock).
     */
    restockProduct(sellerId: string, productId: string, quantity: number): Observable<InventoryItem> {
        return this.http.post<InventoryItem>(
            `${PRODUCTS_API}/seller/${sellerId}/product/${productId}/restock`,
            { quantity }
        );
    }

    /**
     * Add a new product to inventory (creates product in products service).
     */
    addProduct(sellerId: string, item: Partial<InventoryItem>): Observable<Product> {
        const product = {
            name: item.productName,
            description: item.description || item.productName || '',
            price: item.price || 0,
            sellerId: sellerId,
            // photos are uploaded media, sent as {mediaId, alt} in order (PLAN.md 7.2)
            images: toRefs(item.images ?? []),
            category: item.category || 'Uncategorized',
            categoryPath: item.categoryPath || '',
            materials: [], // Default to empty list
            city: item.city || 'Local',
            region: item.region || 'Artisan Workshop',
            latitude: 0.0,
            longitude: 0.0,
            co2EmissionScore: item.co2EmissionScore || 'Low',
            shippingMethod: item.shippingMethod || 'Standard',
            isHandmade: item.isHandmade ?? true,
            localPickup: item.localPickup ?? false,
            stockQuantity: item.stockQuantity || 0,
            lowStockThreshold: item.lowStockThreshold || 5,
            status: 'PENDING'
        };
        return this.http.post<Product>(`${PRODUCTS_API}`, product);
    }

    /**
     * Update full product details in products service.
     */
    updateProduct(sellerId: string, productId: string, item: Partial<InventoryItem>): Observable<InventoryItem> {
        const product = {
            name: item.productName,
            description: item.description,
            price: item.price,
            // undefined keeps the stored photos; an array replaces them
            images: item.images ? toRefs(item.images) : undefined,
            category: item.category,
            categoryPath: item.categoryPath,
            city: item.city,
            region: item.region,
            co2EmissionScore: item.co2EmissionScore,
            shippingMethod: item.shippingMethod,
            isHandmade: item.isHandmade,
            lowStockThreshold: item.lowStockThreshold,
            stockQuantity: item.stockQuantity
        };
        return this.http.put<InventoryItem>(`${PRODUCTS_API}/seller/${sellerId}/product/${productId}`, product);
    }

    /**
     * Remove a product from inventory (deletes from products service).
     */
    removeProduct(sellerId: string, productId: string): Observable<{ message: string }> {
        return this.http.delete<{ message: string }>(`${PRODUCTS_API}/seller/${sellerId}/product/${productId}`);
    }

    /**
     * Get products by category for seller.
     */
    getProductsByCategory(sellerId: string, category: string): Observable<{ items: InventoryItem[]; category: string }> {
        return this.http.get<{ items: InventoryItem[]; category: string }>(
            `${PRODUCTS_API}/seller/${sellerId}/category/${category}`
        );
    }

    /**
     * Create a manual order for off-platform sales.
     */
    createManualOrder(request: ManualOrderRequest): Observable<ManualOrderResponse> {
        return this.http.post<ManualOrderResponse>(`${SELLER_API}/orders/manual`, request);
    }

    /**
     * Get orders by seller ID.
     */
    getOrdersBySeller(sellerId: string): Observable<{ orders: Order[]; totalOrders: number }> {
        return this.http.get<{ orders: Order[]; totalOrders: number }>(`${SELLER_API}/orders/seller/${sellerId}`);
    }

    /**
     * Update order details (variations or shipping address) during pre-processing.
     * Locked once the order moves beyond PROCESSING or gets a shipping label (409).
     */
    updateOrder(orderId: string, orderData: UpdateOrderRequest): Observable<Order> {
        return this.http.put<Order>(`${SELLER_API}/orders/${orderId}/edit`, orderData);
    }

    /**
     * Update order status (e.g., to PROCESSING, SHIPPED, etc.).
     */
    updateOrderStatus(orderId: string, status: string, reason?: string, estimatedDeliveryDays?: number): Observable<Order> {
        return this.http.patch<Order>(`${SELLER_API}/orders/${orderId}/status`, { status, reason, estimatedDeliveryDays });
    }

    /**
     * Automated Eco-Shipping: Best Low-CO2 Carrier selection and label generation.
     */
    generateEcoLabel(orderId: string): Observable<{ label: string }> {
        return this.http.post<{ label: string }>(`${SELLER_API}/orders/${orderId}/eco-label`, {});
    }
}
