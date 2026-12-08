package com.wovely.wovely.security.services;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.wovely.wovely.models.User;

public class UserDetailsImpl implements UserDetails {
    private static final long serialVersionUID = 1L;

    private String id;

    private String username;

    private String email;

    @JsonIgnore
    private String password;

    private Collection<? extends GrantedAuthority> authorities;
    private com.wovely.wovely.models.EAccountStatus accountStatus;
    private java.util.Date suspendedUntil;
    private boolean emailVerified = true;

    public UserDetailsImpl(String id, String username, String email, String password,
            Collection<? extends GrantedAuthority> authorities, com.wovely.wovely.models.EAccountStatus accountStatus, java.util.Date suspendedUntil) {
        this.id = id;
        this.username = username;
        this.email = email;
        this.password = password;
        this.authorities = authorities;
        this.accountStatus = accountStatus;
        this.suspendedUntil = suspendedUntil;
    }

    public static UserDetailsImpl build(User user) {
        List<GrantedAuthority> authorities = user.getRoles().stream()
                .map(role -> new SimpleGrantedAuthority(role.getName().name()))
                .collect(Collectors.toList());

        UserDetailsImpl details = new UserDetailsImpl(
                user.getId(), 
                user.getUsername(), 
                user.getEmail(),
                user.getPassword(), 
                authorities,
                user.getAccountStatus(),
                user.getSuspendedUntil());
        details.emailVerified = user.isEmailVerified();
        return details;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    public String getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    /** PLAN.md 9.1: carried in the access token as {@code ev}; checkout and new listings need it. */
    public boolean isEmailVerified() {
        return emailVerified;
    }

    @Override
    public String getPassword() {
        return password;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        if (accountStatus == com.wovely.wovely.models.EAccountStatus.BANNED) {
            return false;
        }
        if (accountStatus == com.wovely.wovely.models.EAccountStatus.SUSPENDED) {
            // no end date (legacy data) → locked until an admin lifts it: fail closed
            return suspendedUntil != null && !suspendedUntil.after(new java.util.Date());
        }
        return true;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (o == null || getClass() != o.getClass())
            return false;
        UserDetailsImpl user = (UserDetailsImpl) o;
        return Objects.equals(id, user.id);
    }
}
