import { StarInputComponent } from '../shared/star-input/star-input.component';
import { PhotoUploaderComponent } from '../shared/photo-uploader/photo-uploader.component';
import { StoredImage, toRefs } from '../../models/media.model';
import { NgOptimizedImage } from '@angular/common';
import { ChangeDetectionStrategy, Component, OnInit, computed, inject, signal } from '@angular/core';

import { ActivatedRoute, Router, RouterModule } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { OrderService } from '../../services/order.service';
import { ReviewService } from '../../services/review.service';
import { PublicUserService } from '../../services/public-user.service';
import { AuthService } from '../../services/auth.service';
import { Order } from '../../models/order.model';
import { forkJoin } from 'rxjs';
import { ToastService } from '../../services/toast.service';

interface ItemReviewDraft {
  productId: string;
  productName: string;
  imageUrl?: string;
  rating: number;
  comment: string;
  photos: StoredImage[];
}

@Component({
  selector: 'app-review-order',
  imports: [NgOptimizedImage, RouterModule, FormsModule, StarInputComponent, PhotoUploaderComponent],
  templateUrl: './review-order.component.html',
  styleUrl: './review-order.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ReviewOrderComponent implements OnInit {
  private route = inject(ActivatedRoute);
  private router = inject(Router);
  private orderService = inject(OrderService);
  private reviewService = inject(ReviewService);
  private publicUserService = inject(PublicUserService);
  private auth = inject(AuthService);
  private toast = inject(ToastService);

  public order = signal<Order | null>(null);
  public loading = signal<boolean>(true);
  public submitting = signal<boolean>(false);

  // Seller ratings (0 = not rated yet); the server requires 1–5 for each
  readonly overall = signal(0);
  readonly communication = signal(0);
  readonly shipping = signal(0);

  public itemReviews = signal<ItemReviewDraft[]>([]);
  /** Items whose photos are still uploading (PLAN.md 7.2). */
  private readonly uploading = signal<ReadonlySet<string>>(new Set());
  readonly photosBusy = computed(() => this.uploading().size > 0);
  /** Every photo described; descriptions are flagged once posting was tried. */
  readonly photosDescribed = computed(() => this.itemReviews().every((r) => r.photos.every((p) => p.alt.trim())));
  readonly triedPosting = signal(false);

  /** Every rating set: posting partially would save the item reviews and then fail on the seller review. */
  readonly allRated = computed(
    () => this.overall() > 0 && this.communication() > 0 && this.shipping() > 0
      && this.itemReviews().every((r) => r.rating > 0),
  );

  ngOnInit(): void {
    const orderId = this.route.snapshot.paramMap.get('id');
    if (orderId) {
      this.loadOrder(orderId);
    } else {
      this.router.navigate(['/cart'], { queryParams: { tab: 'history' } });
    }
  }

  loadOrder(id: string): void {
    this.loading.set(true);
    this.orderService.getOrderById(id).subscribe({
      next: (order) => {
        this.order.set(order);
        this.itemReviews.set(
          order.items.map((item) => ({
            productId: item.productId,
            productName: item.productName,
            imageUrl: item.imageUrl,
            rating: 0,
            comment: '',
            photos: [],
          })),
        );
        this.loading.set(false);
      },
      error: () => {
        this.router.navigate(['/cart'], { queryParams: { tab: 'history' } });
        this.loading.set(false);
      },
    });
  }

  setItemRating(index: number, rating: number): void {
    this.itemReviews.update((reviews) =>
      reviews.map((review, i) => (i === index ? { ...review, rating } : review)),
    );
  }

  setPhotos(index: number, photos: StoredImage[]): void {
    this.itemReviews.update((reviews) => reviews.map((review, i) => (i === index ? { ...review, photos } : review)));
  }

  setUploading(productId: string, busy: boolean): void {
    this.uploading.update((set) => {
      const next = new Set(set);
      if (busy) next.add(productId);
      else next.delete(productId);
      return next;
    });
  }

  postReviews(): void {
    const user = this.auth.user();
    const order = this.order();
    this.triedPosting.set(true);
    if (!user || !order || !this.allRated() || this.photosBusy()) return;
    if (!this.photosDescribed()) {
      this.toast.info('Describe each photo before posting.');
      return;
    }

    this.submitting.set(true);

    const itemReviewRequests = this.itemReviews().map((ir) => {
      return this.reviewService.createReview({
        productId: ir.productId,
        rating: ir.rating,
        comment: ir.comment,
        photos: toRefs(ir.photos),
      });
    });

    // Add the seller review request
    const sellerReviewRequest = this.publicUserService.postSellerReview(order.sellerId, {
      buyerId: user.id,
      buyerName: user.username,
      overallRating: this.overall(),
      communicationRating: this.communication(),
      shippingRating: this.shipping(),
      comment: '', // Could add a field for this in UI if desired
    });

    forkJoin([...itemReviewRequests, sellerReviewRequest]).subscribe({
      next: () => {
        // Mark items as reviewed in the order service
        const productIds = this.itemReviews().map((ir) => ir.productId);
        this.orderService.markReviewed(order.id, productIds).subscribe(() => {
          this.toast.success('Reviews posted. Thank you.');
          this.router.navigate(['/cart'], { queryParams: { tab: 'history' } });
          this.submitting.set(false);
        });
      },
      error: (err) => {
        this.toast.apiError(err, 'Your reviews weren’t posted. Try again.');
        this.submitting.set(false);
      },
    });
  }
}
