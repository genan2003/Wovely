package com.wovely.products.models;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "products")
@CompoundIndex(name = "status_category", def = "{'status': 1, 'category': 1}")
@CompoundIndex(name = "seller_status", def = "{'sellerId': 1, 'status': 1}")
public class Product {

  /** Moderation/lifecycle states. ARCHIVED = soft-deleted by the seller (PLAN.md 2.8). */
  public static final java.util.Set<String> STATUSES = java.util.Set.of("PENDING", "APPROVED", "REJECTED", "NEEDS_CHANGES", "ARCHIVED");
  public static final String ARCHIVED = "ARCHIVED";

  @Id
  private String id;

  /** Moderation decisions waiting for the relay, stored with the decision itself (PLAN.md 8.3, ADR 0009). */
  @com.fasterxml.jackson.annotation.JsonIgnore
  private java.util.List<com.wovely.common.events.outbox.OutboxEvent> moderationOutbox = new java.util.ArrayList<>();

  private String name;
  private String description;
  /** Price in whole RON cents — the only stored amount (PLAN.md 7.5); {@link #getPrice()} is its decimal view. */
  private Long priceCents;
  private String sellerId;
  /**
   * Legacy free-text image URL (before PLAN.md 7.2), still under its old key. ListingImagesMigration imports it into
   * {@link #images} and clears it; never sent to clients.
   */
  @org.springframework.data.mongodb.core.mapping.Field("imageUrl")
  @com.fasterxml.jackson.annotation.JsonIgnore
  private String externalImageUrl;
  /** Photos, first = cover (PLAN.md 7.2). */
  private java.util.List<ListingImage> images = new java.util.ArrayList<>();
  /** The external URL a migrated photo came from, kept for the record. */
  @com.fasterxml.jackson.annotation.JsonIgnore
  private String legacyImageUrl;
  /** Why a legacy image could not be migrated (e.g. host not allowed), so the migration doesn't retry it forever. */
  @com.fasterxml.jackson.annotation.JsonIgnore
  private String imageMigrationError;
  private String category;
  private String categoryPath; // e.g., "Home & Living > Ceramics > Mugs"
  private java.util.List<String> materials;
  private String city;
  private String region;
  private Double latitude;
  private Double longitude;
  private String co2EmissionScore; // Low, Medium, High
  private String shippingMethod; // e.g., Carbon Neutral Courier
  private Boolean isHandmade;
  /** Buyers may collect the item from the maker (counts as zero-emission delivery). */
  private Boolean localPickup;
  /** Server-derived from shipping method, CO₂ score and local pickup — see {@link #refreshDeliveryEmission()}. */
  @Indexed
  @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
  private EDeliveryEmission deliveryEmission;
  @Indexed
  private String status = "PENDING"; // see STATUSES
  
  // Inventory tracking fields
  // No field defaults: a missing value in a request body must stay null, otherwise partial updates
  // silently reset stock to 0 (bug found by the Postman run, see ProductSecurityTest).
  private Integer stockQuantity;
  private Integer lowStockThreshold;
  /** Read model (PLAN.md 4.2): last inventory version applied to stockQuantity/lowStockThreshold. */
  @com.fasterxml.jackson.annotation.JsonIgnore
  private Long stockVersion;

  /**
   * Outbox (PLAN.md 8.2): grows with every write of the listing and every new review; set together with
   * {@link #outboxPending} by {@code ProductOutboxCallback} in the same document write. ProductEventRelay publishes
   * pending listings as {@code ProductChanged} and clears the flag only if the version is still the one it sent.
   */
  @com.fasterxml.jackson.annotation.JsonIgnore
  private Long contentVersion;
  @Indexed(sparse = true)
  @com.fasterxml.jackson.annotation.JsonIgnore
  private Boolean outboxPending;

  public static final int DEFAULT_LOW_STOCK_THRESHOLD = 5;

  /**
   * Jackson must bind request bodies through this constructor. Jackson 3 would otherwise pick the
   * all-args constructor below (parameter names are compiled in) and its null → 0/5 defaults turned
   * every partial update into "stock = 0".
   */
  @com.fasterxml.jackson.annotation.JsonCreator
  public Product() {
  }

  public Product(String name, String description, Long priceCents, String sellerId, String imageUrl, String category, String categoryPath, java.util.List<String> materials, String city, String region, Double latitude, Double longitude, String co2EmissionScore, String shippingMethod, Boolean isHandmade, Integer stockQuantity, Integer lowStockThreshold) {
    this.name = name;
    this.description = description;
    this.priceCents = priceCents;
    this.sellerId = sellerId;
    this.externalImageUrl = imageUrl;
    this.category = category;
    this.categoryPath = categoryPath;
    this.materials = materials;
    this.city = city;
    this.region = region;
    this.latitude = latitude;
    this.longitude = longitude;
    this.co2EmissionScore = co2EmissionScore;
    this.shippingMethod = shippingMethod;
    this.isHandmade = isHandmade;
    this.stockQuantity = stockQuantity != null ? stockQuantity : 0;
    this.lowStockThreshold = lowStockThreshold != null ? lowStockThreshold : 5;
    this.status = "PENDING";
  }

  public String getId() {
    return id;
  }

  public void setId(String id) {
    this.id = id;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public String getDescription() {
    return description;
  }

  public void setDescription(String description) {
    this.description = description;
  }

  public Long getPriceCents() {
    return priceCents;
  }

  public void setPriceCents(Long priceCents) {
    this.priceCents = priceCents;
  }

  /** Decimal price for JSON clients (scale 2, e.g. 42.50); derived, never stored. */
  @org.springframework.data.annotation.Transient
  @com.fasterxml.jackson.annotation.JsonProperty(value = "price", access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
  public java.math.BigDecimal getPrice() {
    return com.wovely.common.money.Money.toDecimal(priceCents);
  }

  public String getSellerId() {
    return sellerId;
  }

  public void setSellerId(String sellerId) {
    this.sellerId = sellerId;
  }

  /**
   * Read-only alias for one release (PLAN.md 7.2): the cover's {@code card} rendition, for clients that show one
   * picture (cart, orders, inventory). Null without photos; external URLs are never returned.
   */
  public String getImageUrl() {
    return images == null || images.isEmpty() ? null : images.get(0).cardUrl();
  }

  public java.util.List<ListingImage> getImages() {
    return images == null ? java.util.List.of() : images;
  }

  public void setImages(java.util.List<ListingImage> images) {
    this.images = images == null ? new java.util.ArrayList<>() : new java.util.ArrayList<>(images);
  }

  @com.fasterxml.jackson.annotation.JsonIgnore
  public String getExternalImageUrl() {
    return externalImageUrl;
  }

  public void setExternalImageUrl(String externalImageUrl) {
    this.externalImageUrl = externalImageUrl;
  }

  @com.fasterxml.jackson.annotation.JsonIgnore
  public String getLegacyImageUrl() {
    return legacyImageUrl;
  }

  public void setLegacyImageUrl(String legacyImageUrl) {
    this.legacyImageUrl = legacyImageUrl;
  }

  @com.fasterxml.jackson.annotation.JsonIgnore
  public String getImageMigrationError() {
    return imageMigrationError;
  }

  public void setImageMigrationError(String imageMigrationError) {
    this.imageMigrationError = imageMigrationError;
  }

  public String getCategory() {
    return category;
  }

  public void setCategory(String category) {
    this.category = category;
  }

  public String getCategoryPath() {
    return categoryPath;
  }

  public void setCategoryPath(String categoryPath) {
    this.categoryPath = categoryPath;
  }

  public java.util.List<String> getMaterials() {
    return materials;
  }

  public void setMaterials(java.util.List<String> materials) {
    this.materials = materials;
  }

  public String getCity() {
    return city;
  }

  public void setCity(String city) {
    this.city = city;
  }

  public String getRegion() {
    return region;
  }

  public void setRegion(String region) {
    this.region = region;
  }

  public Double getLatitude() {
    return latitude;
  }

  public void setLatitude(Double latitude) {
    this.latitude = latitude;
  }

  public Double getLongitude() {
    return longitude;
  }

  public void setLongitude(Double longitude) {
    this.longitude = longitude;
  }

  public String getCo2EmissionScore() {
    return co2EmissionScore;
  }

  public void setCo2EmissionScore(String co2EmissionScore) {
    this.co2EmissionScore = co2EmissionScore;
  }

  public String getShippingMethod() {
    return shippingMethod;
  }

  public void setShippingMethod(String shippingMethod) {
    this.shippingMethod = shippingMethod;
  }

  public Boolean getHandmade() {
    return isHandmade;
  }

  public void setHandmade(Boolean handmade) {
    isHandmade = handmade;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public Long getStockVersion() {
    return stockVersion;
  }

  public void setStockVersion(Long stockVersion) {
    this.stockVersion = stockVersion;
  }

  @com.fasterxml.jackson.annotation.JsonIgnore
  public Long getContentVersion() {
    return contentVersion;
  }

  public void setContentVersion(Long contentVersion) {
    this.contentVersion = contentVersion;
  }

  @com.fasterxml.jackson.annotation.JsonIgnore
  public Boolean getOutboxPending() {
    return outboxPending;
  }

  public void setOutboxPending(Boolean outboxPending) {
    this.outboxPending = outboxPending;
  }

  public Boolean getLocalPickup() {
    return localPickup;
  }

  public void setLocalPickup(Boolean localPickup) {
    this.localPickup = localPickup;
  }

  public EDeliveryEmission getDeliveryEmission() {
    return deliveryEmission;
  }

  /** Read-only in JSON: the level is always recomputed (PLAN.md 3.5). */
  public void setDeliveryEmission(EDeliveryEmission deliveryEmission) {
    this.deliveryEmission = deliveryEmission;
  }

  /** Recompute {@link #deliveryEmission}; call after any change to shipping, CO₂ score or pickup. */
  public Product refreshDeliveryEmission() {
    this.deliveryEmission = EDeliveryEmission.classify(shippingMethod, co2EmissionScore, localPickup);
    return this;
  }

  public Integer getStockQuantity() {
    return stockQuantity;
  }

  public void setStockQuantity(Integer stockQuantity) {
    this.stockQuantity = stockQuantity;
  }

  public Integer getLowStockThreshold() {
    return lowStockThreshold;
  }

  public void setLowStockThreshold(Integer lowStockThreshold) {
    this.lowStockThreshold = lowStockThreshold;
  }

  public boolean isLowStock() {
    return stockQuantity != null && stockQuantity <= (lowStockThreshold != null ? lowStockThreshold : DEFAULT_LOW_STOCK_THRESHOLD);
  }

  public boolean isOutOfStock() {
    return stockQuantity == null || stockQuantity == 0;
  }

  @com.fasterxml.jackson.annotation.JsonIgnore
  public java.util.List<com.wovely.common.events.outbox.OutboxEvent> getModerationOutbox() {
    if (moderationOutbox == null) {
      moderationOutbox = new java.util.ArrayList<>();
    }
    return moderationOutbox;
  }

  public void setModerationOutbox(java.util.List<com.wovely.common.events.outbox.OutboxEvent> moderationOutbox) {
    this.moderationOutbox = moderationOutbox == null ? new java.util.ArrayList<>() : new java.util.ArrayList<>(moderationOutbox);
  }
}
