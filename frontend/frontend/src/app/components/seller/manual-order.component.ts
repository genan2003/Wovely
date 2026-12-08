import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, signal, computed, inject } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { InventoryService } from '../../services/inventory.service';
import { InventoryItem } from '../../models/inventory.model';
import {
  ManualOrderRequest,
  ManualOrderItem,
  ManualOrderResponse,
} from '../../models/manual-order.model';
import { AuthService } from '../../services/auth.service';
import { HttpErrorResponse } from '@angular/common/http';
import { Subscription } from 'rxjs';
import { MediaService, UploadError } from '../../services/media.service';
import { SearchService } from '../../services/search.service';
import { PhotoLookupResult, PhotoMatch } from '../../models/search.model';

/** Where "find by photo" is (PLAN.md 7.3). */
export type LookupStage = 'idle' | 'uploading' | 'searching' | 'done' | 'error';

/** Lower-case, accents removed: "Coș" finds "cos". */
export function fold(text: string): string {
  return text.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().trim();
}

@Component({
  selector: 'app-manual-order',
  imports: [ReactiveFormsModule, DecimalPipe],
  templateUrl: './manual-order.component.html',
  styleUrls: ['./manual-order.component.css'],
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ManualOrderComponent implements OnInit {
  inventoryService = inject(InventoryService);
  auth = inject(AuthService);

  private fb = inject(FormBuilder);
  private media = inject(MediaService);
  private search = inject(SearchService);
  private destroyRef = inject(DestroyRef);

  // Find by name or by photo (Story 2, PLAN.md 7.3)
  nameQuery = signal('');
  lookupStage = signal<LookupStage>('idle');
  lookupPercent = signal(0);
  lookupPreview = signal<string | null>(null);
  lookupResult = signal<PhotoLookupResult | null>(null);
  lookupError = signal<string | null>(null);
  /** The upload/search in flight; a new photo or "Clear" cancels it, so a stale answer never shows. */
  private lookupRun: Subscription | null = null;

  form = this.fb.nonNullable.group({
    buyerName: ['', Validators.required],
    buyerEmail: ['', Validators.email],
    buyerPhone: [''],
    shippingAddress: ['', Validators.required],
    notes: [''],
    paymentMethod: ['CASH'],
    orderSource: ['CRAFT_FAIR'],
  });

  // Cart state
  cartItems = signal<ManualOrderItem[]>([]);
  selectedProducts = signal<Map<string, number>>(new Map()); // productId -> quantity

  // Inventory state
  inventoryItems = signal<InventoryItem[]>([]);
  loading = signal<boolean>(false);
  submitting = signal<boolean>(false);
  error = signal<string | null>(null);
  successMessage = signal<string | null>(null);
  showSuccessModal = signal<boolean>(false);
  createdOrderNumber = signal<string>('');

  sellerId: string = '';
  sellerName: string = '';

  ngOnInit(): void {
    this.destroyRef.onDestroy(() => this.clearLookup());
    const user = this.auth.user();
    if (user) {
      this.sellerId = user.id;
      this.sellerName = user.username;
      this.loadInventory();
    }
  }

  loadInventory(): void {
    this.loading.set(true);
    this.inventoryService.getInventory(this.sellerId).subscribe({
      next: (response: { items: InventoryItem[] }) => {
        this.inventoryItems.set(response.items);
        this.loading.set(false);
      },
      error: () => {
        this.error.set('Your products couldn’t be loaded.');
        this.loading.set(false);
      },
    });
  }

  // Computed properties
  filteredProducts = computed(() => {
    const q = fold(this.nameQuery());
    const items = this.inventoryItems();
    return q ? items.filter((p) => fold(p.productName ?? '').includes(q)) : items;
  });

  /** Matches the seller can still add (their listing is in the inventory list). */
  lookupMatches = computed(() => {
    const known = new Set(this.inventoryItems().map((p) => p.productId));
    return (this.lookupResult()?.matches ?? []).filter((m) => known.has(m.productId));
  });

  /** A photo from the camera or the files: upload it (purpose LOOKUP, private, gone in an hour), then search with it. */
  findByPhoto(input: HTMLInputElement): void {
    const file = input.files?.[0];
    input.value = ''; // the same photo can be picked again
    if (!file) {
      return;
    }
    this.clearLookup();
    const problem = MediaService.problemWith(file);
    if (problem) {
      this.lookupStage.set('error');
      this.lookupError.set(problem);
      return;
    }
    this.lookupPreview.set(URL.createObjectURL(file));
    this.lookupStage.set('uploading');
    this.lookupRun = this.media.upload(file, 'LOOKUP').subscribe({
      next: (e) => {
        if (e.kind === 'progress') {
          this.lookupPercent.set(e.percent);
        } else {
          this.lookupStage.set('searching');
          this.runLookup(e.image.mediaId);
        }
      },
      error: (err: unknown) => this.failLookup(err instanceof UploadError ? err.message : 'The photo could not be uploaded. Try again.'),
    });
  }

  private runLookup(mediaId: string): void {
    this.lookupRun?.unsubscribe();
    this.lookupRun = this.search.photoLookup(mediaId).subscribe({
      next: (result) => {
        this.lookupResult.set(result);
        this.lookupStage.set('done');
      },
      error: (err: HttpErrorResponse) =>
        this.failLookup(err.status === 503
          ? 'Photo search is resting for a moment. Find the item by name meanwhile.'
          : err.error?.message ?? 'The photo could not be searched with. Try again.'),
    });
  }

  private failLookup(message: string): void {
    this.lookupStage.set('error');
    this.lookupError.set(message);
  }

  /** Adds a match to the sale (once). */
  addMatch(match: PhotoMatch): void {
    if (!this.isSelected(match.productId)) {
      this.toggleProductSelection(match.productId);
    }
  }

  clearLookup(): void {
    this.lookupRun?.unsubscribe();
    this.lookupRun = null;
    const preview = this.lookupPreview();
    if (preview) {
      URL.revokeObjectURL(preview);
    }
    this.lookupPreview.set(null);
    this.lookupResult.set(null);
    this.lookupError.set(null);
    this.lookupPercent.set(0);
    this.lookupStage.set('idle');
  }

  /** 0.97 → 97. */
  percent(similarity: number): number {
    return Math.round(Math.max(0, Math.min(1, similarity)) * 100);
  }

  cartTotal = computed(() => {
    return this.cartItems().reduce((total, item) => total + item.price * item.quantity, 0);
  });

  cartItemCount = computed(() => {
    return this.cartItems().reduce((count, item) => count + item.quantity, 0);
  });

  // Product selection
  toggleProductSelection(productId: string): void {
    const current = this.selectedProducts();
    const newMap = new Map(current);

    if (newMap.has(productId)) {
      newMap.delete(productId);
      this.removeFromCart(productId);
    } else {
      newMap.set(productId, 1);
      this.addToCart(productId);
    }

    this.selectedProducts.set(newMap);
  }

  isSelected(productId: string): boolean {
    return this.selectedProducts().has(productId);
  }

  updateQuantity(productId: string, quantity: number): void {
    if (quantity < 1) {
      this.removeFromCart(productId);
      return;
    }

    const product = this.inventoryItems().find((p) => p.productId === productId);
    if (!product) {
      return;
    }

    const current = this.selectedProducts();
    const newMap = new Map(current);
    newMap.set(productId, quantity);
    this.selectedProducts.set(newMap);

    // Update cart
    this.cartItems.update((cart) =>
      cart.map((item) => (item.productId === productId ? { ...item, quantity } : item)),
    );
  }

  getSelectedQuantity(productId: string): number {
    return this.selectedProducts().get(productId) || 0;
  }

  // Cart management
  addToCart(productId: string): void {
    const product = this.inventoryItems().find((p) => p.productId === productId);
    if (!product) return;

    this.cartItems.update((cart) =>
      cart.some((item) => item.productId === productId)
        ? cart.map((item) =>
            item.productId === productId ? { ...item, quantity: item.quantity + 1 } : item,
          )
        : [
            ...cart,
            {
              productId: product.productId,
              productName: product.productName,
              quantity: 1,
              price: product.price,
              imageUrl: product.imageUrl,
            },
          ],
    );
  }

  removeFromCart(productId: string): void {
    const cart = this.cartItems().filter((item) => item.productId !== productId);
    this.cartItems.set(cart);

    const current = this.selectedProducts();
    const newMap = new Map(current);
    newMap.delete(productId);
    this.selectedProducts.set(newMap);
  }

  // Form submission
  submitOrder(): void {
    this.error.set(null);
    this.successMessage.set(null);

    // Validation
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    if (this.cartItems().length === 0) {
      this.error.set('Add at least one product to the order.');
      return;
    }

    this.submitting.set(true);

    const values = this.form.getRawValue();
    const orderRequest: ManualOrderRequest = {
      sellerId: this.sellerId,
      sellerName: this.sellerName,
      buyerName: values.buyerName,
      buyerEmail: values.buyerEmail || undefined,
      buyerPhone: values.buyerPhone || undefined,
      shippingAddress: values.shippingAddress,
      items: this.cartItems(),
      notes: values.notes || undefined,
      paymentMethod: values.paymentMethod,
      source: values.orderSource,
    };

    this.inventoryService.createManualOrder(orderRequest).subscribe({
      next: (response: ManualOrderResponse) => {
        this.submitting.set(false);
        this.createdOrderNumber.set(response.orderNumber);
        this.showSuccessModal.set(true);
        this.resetForm();
        this.loadInventory(); // Reload to get updated stock
      },
      error: (err: HttpErrorResponse) => {
        this.submitting.set(false);
        this.error.set(err.error?.message || 'The order wasn’t created. Try again.');
      },
    });
  }

  resetForm(): void {
    this.form.reset();
    this.cartItems.set([]);
    this.selectedProducts.set(new Map());
  }

  closeSuccessModal(): void {
    this.showSuccessModal.set(false);
  }

  getStockClass(item: InventoryItem): string {
    if (item.isOutOfStock) return 'out-of-stock';
    if (item.isLowStock) return 'low-stock';
    return 'in-stock';
  }
}
