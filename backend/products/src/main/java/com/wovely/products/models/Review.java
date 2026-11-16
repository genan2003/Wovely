package com.wovely.products.models;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import java.time.LocalDateTime;
import java.util.List;

@Document(collection = "reviews")
public class Review {
  @Id
  private String id;
  private String productId;
  private String userId;
  private String username;
  private int rating; // 1 to 5
  private String comment;
  /** Uploaded photos (PLAN.md 7.2). */
  private List<ListingImage> photos = new java.util.ArrayList<>();
  private LocalDateTime createdAt;
  /** Server-computed: the author has received an order containing this product (PLAN.md 3.3). */
  private boolean verifiedPurchase;

  public Review() {
    this.createdAt = LocalDateTime.now();
  }

  public Review(String productId, String userId, String username, int rating, String comment) {
    this.productId = productId;
    this.userId = userId;
    this.username = username;
    this.rating = rating;
    this.comment = comment;
    this.createdAt = LocalDateTime.now();
  }

  public String getId() {
    return id;
  }

  public void setId(String id) {
    this.id = id;
  }

  public String getProductId() {
    return productId;
  }

  public void setProductId(String productId) {
    this.productId = productId;
  }

  public String getUserId() {
    return userId;
  }

  public void setUserId(String userId) {
    this.userId = userId;
  }

  public String getUsername() {
    return username;
  }

  public void setUsername(String username) {
    this.username = username;
  }

  public int getRating() {
    return rating;
  }

  public void setRating(int rating) {
    this.rating = rating;
  }

  public String getComment() {
    return comment;
  }

  public void setComment(String comment) {
    this.comment = comment;
  }

  public List<ListingImage> getPhotos() {
    return photos == null ? List.of() : photos;
  }

  public void setPhotos(List<ListingImage> photos) {
    this.photos = photos == null ? new java.util.ArrayList<>() : new java.util.ArrayList<>(photos);
  }

  /** Read-only alias for one release: the {@code card} rendition of each photo. */
  public List<String> getPhotoUrls() {
    return getPhotos().stream().map(ListingImage::cardUrl).toList();
  }


  public boolean isVerifiedPurchase() {
    return verifiedPurchase;
  }

  public void setVerifiedPurchase(boolean verifiedPurchase) {
    this.verifiedPurchase = verifiedPurchase;
  }

  public LocalDateTime getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(LocalDateTime createdAt) {
    this.createdAt = createdAt;
  }
}
