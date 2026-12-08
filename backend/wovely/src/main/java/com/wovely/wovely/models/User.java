package com.wovely.wovely.models;

import java.util.HashSet;
import java.util.Set;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.DBRef;
import org.springframework.data.mongodb.core.mapping.Document;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Document(collection = "users")
public class User {
    @Id
    private String id;

    /** Notification events written with this document and published by the outbox relay (PLAN.md 8.3, ADR 0009). */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private java.util.List<com.wovely.common.events.outbox.OutboxEvent> outbox = new java.util.ArrayList<>();

    @NotBlank
    @Size(max = 20)
    private String username;

    @NotBlank
    @Size(max = 50)
    @Email
    private String email;

    @NotBlank
    @Size(max = 120)
    private String password;

    @DBRef
    private Set<Role> roles = new HashSet<>();

    private int strikes = 0;
    
    private EAccountStatus accountStatus = EAccountStatus.ACTIVE;
    
    private java.util.Date suspendedUntil;

    private String fullName;

    /** PLAN.md 9.1: {@code false} until the signup link is used; {@code null} = account from before 9.1 (verified). */
    private Boolean emailVerified;
    /** A new address waiting for its confirmation link (change of email). */
    private String pendingEmail;

    // Seller profile fields
    private String makerStory;
    /** The maker's workshop photo, uploaded through the media service (PLAN.md 7.2). */
    private ProfileImage workshopImage;
    private String city;
    private String region;

    /** Shipping address book (max {@code AddressService.MAX_ADDRESSES}); exactly one default when non-empty. */
    private java.util.List<Address> addresses = new java.util.ArrayList<>();

    public User() {
    }

    public User(String username, String email, String password) {
        this.username = username;
        this.email = email;
        this.password = password;
        this.strikes = 0;
        this.accountStatus = EAccountStatus.ACTIVE;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public Set<Role> getRoles() {
        return roles;
    }

    public void setRoles(Set<Role> roles) {
        this.roles = roles;
    }

    public int getStrikes() {
        return strikes;
    }

    public void setStrikes(int strikes) {
        this.strikes = strikes;
    }

    public EAccountStatus getAccountStatus() {
        return accountStatus;
    }

    public void setAccountStatus(EAccountStatus accountStatus) {
        this.accountStatus = accountStatus;
    }

    public java.util.Date getSuspendedUntil() {
        return suspendedUntil;
    }

    public void setSuspendedUntil(java.util.Date suspendedUntil) {
        this.suspendedUntil = suspendedUntil;
    }

    public String getFullName() {
        return fullName;
    }

    public void setFullName(String fullName) {
        this.fullName = fullName;
    }

    public String getMakerStory() {
        return makerStory;
    }

    public void setMakerStory(String makerStory) {
        this.makerStory = makerStory;
    }

    /** Read-only alias for one release: the workshop photo's {@code card} rendition. */
    public String getWorkshopImageUrl() {
        return workshopImage == null ? null : workshopImage.cardUrl();
    }

    public ProfileImage getWorkshopImage() {
        return workshopImage;
    }

    public void setWorkshopImage(ProfileImage workshopImage) {
        this.workshopImage = workshopImage;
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

    public java.util.List<Address> getAddresses() {
        if (addresses == null) {
            addresses = new java.util.ArrayList<>();
        }
        return addresses;
    }

    public void setAddresses(java.util.List<Address> addresses) { this.addresses = addresses; }

    /**
     * Status as it applies at {@code now}: a suspension whose end has passed counts as ACTIVE even
     * before {@code UserPenaltyService#liftExpiredSuspensions} has written that back. A suspension
     * without an end date (legacy data) stays SUSPENDED.
     */
    public EAccountStatus effectiveStatus(java.util.Date now) {
        if (accountStatus == EAccountStatus.SUSPENDED && suspendedUntil != null && !suspendedUntil.after(now)) {
            return EAccountStatus.ACTIVE;
        }
        return accountStatus == null ? EAccountStatus.ACTIVE : accountStatus;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public java.util.List<com.wovely.common.events.outbox.OutboxEvent> getOutbox() {
        if (outbox == null) {
            outbox = new java.util.ArrayList<>();
        }
        return outbox;
    }

    public void setOutbox(java.util.List<com.wovely.common.events.outbox.OutboxEvent> outbox) {
        this.outbox = outbox == null ? new java.util.ArrayList<>() : new java.util.ArrayList<>(outbox);
    }

    public boolean isEmailVerified() {
        return emailVerified == null || emailVerified;
    }

    public void setEmailVerified(boolean emailVerified) {
        this.emailVerified = emailVerified;
    }

    public String getPendingEmail() {
        return pendingEmail;
    }

    public void setPendingEmail(String pendingEmail) {
        this.pendingEmail = pendingEmail;
    }
}
