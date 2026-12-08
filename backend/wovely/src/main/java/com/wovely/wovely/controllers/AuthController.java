package com.wovely.wovely.controllers;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.wovely.models.ERole;
import com.wovely.wovely.models.Role;
import com.wovely.wovely.models.User;
import com.wovely.wovely.payload.request.LoginRequest;
import com.wovely.wovely.payload.request.SignupRequest;
import com.wovely.wovely.payload.response.JwtResponse;
import com.wovely.wovely.payload.response.MessageResponse;
import com.wovely.wovely.repository.RoleRepository;
import com.wovely.wovely.repository.UserRepository;
import com.wovely.wovely.services.RefreshTokenService;
import com.wovely.wovely.security.AuthCookies;
import com.wovely.wovely.security.jwt.JwtUtils;
import com.wovely.wovely.security.services.UserDetailsImpl;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    @Autowired
    AuthenticationManager authenticationManager;

    @Autowired
    UserRepository userRepository;

    @Autowired
    RoleRepository roleRepository;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    JwtUtils jwtUtils;

    @Autowired
    RefreshTokenService refreshTokenService;

    @Autowired
    AuthCookies authCookies;

    @Autowired
    com.wovely.wovely.services.AccountService accountService;

    /** PLAN.md 9.1 bodies. */
    public record TokenRequest(@jakarta.validation.constraints.NotBlank String token) {
    }

    public record ForgotPasswordRequest(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Email
            @jakarta.validation.constraints.Size(max = 50) String email) {
    }

    public record ResetPasswordRequest(@jakarta.validation.constraints.NotBlank String token,
            @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(min = 6, max = 40) String password) {
    }

    /** Confirms an email address from its link; works without a session (the link may open on another device). */
    @PostMapping("/verify-email")
    public java.util.Map<String, Object> verifyEmail(@Valid @RequestBody TokenRequest request) {
        User user = accountService.verifyEmail(request.token());
        return java.util.Map.of("message", "Your email address is confirmed", "emailVerified", true,
                "email", user.getEmail());
    }

    /**
     * Always 202 with the same body, whether or not the address has an account (no enumeration). The lookup and the
     * email run off the request thread. The gateway limits this route harder than the rest of /api/auth.
     */
    @PostMapping("/forgot-password")
    public ResponseEntity<MessageResponse> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        accountService.forgotPassword(request.email());
        return ResponseEntity.accepted().body(new MessageResponse(
                "If an account uses that address, we have sent it a link to choose a new password."));
    }

    /** Sets a new password from a reset link (30 min, single use) and signs the account out everywhere. */
    @PostMapping("/reset-password")
    public MessageResponse resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        accountService.resetPassword(request.token(), request.password());
        return new MessageResponse("Your password is changed. Sign in with the new one.");
    }

    @PostMapping("/signin")
    public ResponseEntity<JwtResponse> authenticateUser(@Valid @RequestBody LoginRequest loginRequest,
            HttpServletResponse response) {

        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(loginRequest.getUsername(), loginRequest.getPassword()));

        SecurityContextHolder.getContext().setAuthentication(authentication);
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        authCookies.write(response, refreshTokenService.issue(userDetails.getId()), refreshTokenService.validity());
        return ResponseEntity.ok(session(userDetails, jwtUtils.generateJwtToken(authentication)));
    }

    /**
     * Exchanges the refresh-token cookie for a new access token and rotates both cookies (PLAN.md 2.9, 11.2).
     * Needs the CSRF token in {@code X-XSRF-TOKEN} (403 otherwise). Banned/suspended users are refused and signed
     * out everywhere. Every 401 also clears the cookies, so the SPA stops trying.
     */
    @PostMapping("/refresh")
    public ResponseEntity<JwtResponse> refresh(
            @CookieValue(name = AuthCookies.REFRESH, required = false) String refreshToken,
            @RequestHeader(name = AuthCookies.CSRF_HEADER, required = false) String csrfToken,
            HttpServletResponse response) {
        var rotation = refreshTokenService.rotate(refreshToken, csrfToken);
        User user = rotation.flatMap(r -> userRepository.findById(r.userId())).orElse(null);
        if (user == null) {
            authCookies.clear(response);
            throw new BadCredentialsException("Invalid refresh token");
        }
        UserDetailsImpl details = UserDetailsImpl.build(user);
        if (!details.isAccountNonLocked()) {
            refreshTokenService.revokeAll(user.getId());
            authCookies.clear(response);
            throw new LockedException("Account is locked");
        }
        authCookies.write(response, rotation.get().session(), refreshTokenService.validity());
        return ResponseEntity.ok(session(details, jwtUtils.generateJwtToken(details)));
    }

    /**
     * Revokes the session in the refresh-token cookie and clears both cookies. Idempotent: 200 without a cookie too;
     * a known session without its CSRF token is 403 and left alone.
     */
    @PostMapping("/signout")
    public ResponseEntity<MessageResponse> signout(
            @CookieValue(name = AuthCookies.REFRESH, required = false) String refreshToken,
            @RequestHeader(name = AuthCookies.CSRF_HEADER, required = false) String csrfToken,
            HttpServletResponse response) {
        refreshTokenService.revoke(refreshToken, csrfToken);
        authCookies.clear(response);
        return ResponseEntity.ok(new MessageResponse("Signed out"));
    }

    private JwtResponse session(UserDetailsImpl details, String accessToken) {
        List<String> roles = details.getAuthorities().stream().map(a -> a.getAuthority()).collect(Collectors.toList());
        return new JwtResponse(accessToken, details.getId(), details.getUsername(), details.getEmail(), roles)
                .withEmailVerified(details.isEmailVerified())
                .withExpiry(jwtUtils.getJwtExpirationMs());
    }

    @PostMapping("/signup")
    public ResponseEntity<?> registerUser(@Valid @RequestBody SignupRequest signUpRequest) {
        if (userRepository.existsByUsername(signUpRequest.getUsername())) {
            return ResponseEntity
                    .badRequest()
                    .body(new MessageResponse("Error: Username is already taken!"));
        }

        if (userRepository.existsByEmail(signUpRequest.getEmail())) {
            return ResponseEntity
                    .badRequest()
                    .body(new MessageResponse("Error: Email is already in use!"));
        }

        // Create new user's account
        User user = new User(signUpRequest.getUsername(),
                signUpRequest.getEmail(),
                encoder.encode(signUpRequest.getPassword()));

        Set<String> strRoles = signUpRequest.getRoles();
        if (strRoles != null && strRoles.stream().anyMatch(r -> "admin".equalsIgnoreCase(r))) {
            // Admins are created by the seeder or by another admin, never via public signup (PLAN.md 1.1)
            return ResponseEntity
                    .badRequest()
                    .body(new MessageResponse("Error: Role 'admin' cannot be self-assigned."));
        }
        // Self-service accounts are buyers ("user", the default) or makers ("seller"). Listings still need an
        // admin's approval before buyers see them, so becoming a seller grants no reach on its own.
        Set<ERole> wanted = new HashSet<>();
        for (String role : strRoles == null || strRoles.isEmpty() ? Set.of("user") : strRoles) {
            switch (role == null ? "" : role.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "user" -> wanted.add(ERole.ROLE_USER);
                case "seller" -> wanted.add(ERole.ROLE_SELLER);
                default -> {
                    return ResponseEntity.badRequest()
                            .body(new MessageResponse("Error: Unknown role '" + role + "'. Use 'user' or 'seller'."));
                }
            }
        }
        Set<Role> roles = new HashSet<>();
        for (ERole name : wanted) {
            roles.add(roleRepository.findByName(name)
                    .orElseThrow(() -> new IllegalStateException("Role " + name + " is not seeded")));
        }

        user.setRoles(roles);
        user.setEmailVerified(false); // PLAN.md 9.1: confirmed by the emailed link
        User saved = userRepository.save(user);
        accountService.sendVerification(saved == null ? user : saved);

        return ResponseEntity.ok(new MessageResponse("User registered successfully!"));
    }
}
