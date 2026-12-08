package com.wovely.products.controllers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.wovely.products.models.Review;
import com.wovely.products.repository.ReviewRepository;
import com.wovely.common.error.ApiException;
import com.wovely.common.security.JwtPrincipal;
import com.wovely.common.security.OwnershipGuard;
import java.util.List;
import java.util.Map;
import java.util.HashMap;

@RestController
@RequestMapping("/api/reviews")
public class ReviewController {

  @Autowired
  ReviewRepository reviewRepository;

  @Autowired
  com.wovely.products.clients.PurchaseVerificationClient purchaseVerification;

  @Autowired
  com.wovely.common.media.MediaClient media;

  /** A new review changes the listing's rating in the search index (PLAN.md 8.2). */
  @Autowired
  com.wovely.products.messaging.ProductOutbox outbox;

  @GetMapping("/product/{productId}")
  public ResponseEntity<?> getProductReviews(@PathVariable String productId) {
    try {
      List<Review> reviews = reviewRepository.findByProductId(productId);
      
      double averageRating = reviews.stream()
          .mapToInt(Review::getRating)
          .average()
          .orElse(0.0);

      Map<String, Object> response = new HashMap<>();
      response.put("reviews", reviews);
      response.put("averageRating", averageRating);
      response.put("totalReviews", reviews.size());

      return ResponseEntity.ok(response);
    } catch (Exception e) {
      return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
    }
  }

  /**
   * Create a review as the authenticated caller. {@code userId}/{@code username} from the body are ignored.
   * One review per user and product (409 otherwise). {@code verifiedPurchase} is asked from core and
   * never taken from the body (PLAN.md 3.3).
   */
  @PostMapping
  public ResponseEntity<Review> createReview(@jakarta.validation.Valid @RequestBody com.wovely.products.payload.ReviewRequest review) {
    JwtPrincipal caller = OwnershipGuard.current();
    if (caller == null || caller.userId() == null) {
      throw ApiException.forbidden("Token has no user id; please sign in again");
    }
    if (reviewRepository.existsByProductIdAndUserId(review.productId(), caller.userId())) {
      throw ApiException.conflict("You have already reviewed this product");
    }
    if (review.photoUrls() != null && !review.photoUrls().isEmpty()) {
      throw ApiException.badRequest("photoUrls is no longer accepted: upload photos and send them as photos");
    }
    Review toSave = new Review(
        review.productId(),
        caller.userId(),
        caller.username(),
        review.rating(),
        review.comment());
    toSave.setId(new org.bson.types.ObjectId().toHexString());
    List<com.wovely.products.payload.ImageRequest> photos = review.photos() == null ? List.of() : review.photos();
    List<String> ids = photos.stream().map(p -> p.mediaId().trim()).toList();
    String target = "review:" + toSave.getId();
    // the caller's own REVIEW uploads only; all or nothing (IDOR guard, PLAN.md 7.2)
    Map<String, com.wovely.common.events.MediaRef> refs = new HashMap<>();
    media.attach(caller.userId(), "REVIEW", ids, target).forEach(ref -> refs.put(ref.id(), ref));
    toSave.setPhotos(photos.stream()
        .map(p -> com.wovely.products.models.ListingImage.of(refs.get(p.mediaId().trim()), p.alt().trim()))
        .toList());
    toSave.setVerifiedPurchase(purchaseVerification.hasReceived(caller.userId(), review.productId()));
    try {
      Review saved = reviewRepository.save(toSave);
      outbox.touch(saved.getProductId());
      return new ResponseEntity<>(saved, HttpStatus.CREATED);
    } catch (RuntimeException e) {
      media.release(ids, target);
      throw e;
    }
  }
}
