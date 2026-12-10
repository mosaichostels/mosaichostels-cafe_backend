package com.hostel.ordering.service;

import com.hostel.ordering.model.User;
import com.hostel.ordering.repository.UserRepository;
import com.hostel.ordering.security.JwtUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.util.Collection;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

@Service
public class AuthService {
    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    @Autowired
    AuthenticationManager authenticationManager;

    @Autowired
    UserRepository userRepository;

    @Autowired
    MongoTemplate mongoTemplate;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    JwtUtils jwtUtils;

    @Autowired
    AuditService auditService;

    @Autowired
    RoleHierarchy roleHierarchy;

    // Older Android builds only look for ROLE_ADMIN, so a SuperAdmin must also report it.
    private List<String> expandRoles(Collection<String> roles) {
        return roleHierarchy.getReachableGrantedAuthorities(
                        roles.stream().map(AuthService::withRolePrefix).map(SimpleGrantedAuthority::new).toList())
                .stream().map(GrantedAuthority::getAuthority).distinct().toList();
    }

    // Legacy rows may store "ADMIN"; login sees ROLE_ADMIN via UserDetailsService, so refresh must agree.
    private static String withRolePrefix(String role) {
        String r = role.trim().toUpperCase(java.util.Locale.ROOT);
        return r.startsWith("ROLE_") ? r : "ROLE_" + r;
    }

    public Map<String, Object> login(String username, String password) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("Username cannot be empty");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("Password cannot be empty");
        }

        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(username, password));

        SecurityContextHolder.getContext().setAuthentication(authentication);
        String jwt = jwtUtils.generateJwtToken(authentication);

        org.springframework.security.core.userdetails.User userDetails =
                (org.springframework.security.core.userdetails.User) authentication.getPrincipal();

        Map<String, Object> response = new HashMap<>();
        response.put("token", jwt);
        response.put("username", userDetails.getUsername());
        response.put("roles", expandRoles(userDetails.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).toList()));

        log.info("User {} logged in successfully", userDetails.getUsername());
        auditService.logAction("LOGIN_SUCCESS", "User logged in: " + userDetails.getUsername());
        return response;
    }

    public Map<String, Object> refreshToken(String token) {
        // Check if token can be refreshed (not blacklisted, not too stale)
        if (!jwtUtils.isRefreshable(token)) {
            throw new IllegalArgumentException("Token cannot be refreshed");
        }

        // Try to validate token; if expired, extract username from expired claims
        String username;
        try {
            username = jwtUtils.getUserNameFromExpiredToken(token);
        } catch (Exception e) {
            log.error("Failed to refresh token: {}", e.getMessage());
            throw new IllegalArgumentException("Invalid token");
        }

        // Load user and generate new token
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));

        // A logout raises this watermark, revoking every token issued before it. The
        // in-memory blacklist alone would not survive a backend restart.
        if (jwtUtils.isIssuedBeforeValidFrom(token, user.getTokensValidFrom())) {
            throw new IllegalArgumentException("Token was revoked by logout");
        }

        // Create authentication object for token generation
        Set<org.springframework.security.core.GrantedAuthority> authorities = new java.util.HashSet<>();
        user.getRoles().forEach(role -> authorities.add(new org.springframework.security.core.authority.SimpleGrantedAuthority(role)));

        // generateJwtToken() reads the username off a UserDetails principal, not a raw
        // String - passing the String directly threw ClassCastException on every refresh.
        org.springframework.security.core.userdetails.User principal =
                new org.springframework.security.core.userdetails.User(user.getUsername(), user.getPassword(), authorities);
        Authentication authentication = new UsernamePasswordAuthenticationToken(
                principal, null, authorities);

        String newToken = jwtUtils.generateJwtToken(authentication);

        // The old token is deliberately NOT blacklisted here. A refresh is not reliably
        // acknowledged: when the client times out or the Space drops the response after this
        // method has run, blacklisting leaves the client holding a token the server has already
        // rejected, so every later refresh 401s - one lost response, a permanently dead session.
        // It also makes a client-side retry of a refresh fail by construction. The old token
        // expires on its own (config.jwtExpirationMs, 1h); real revocation is the persisted
        // tokensValidFrom watermark raised by logout(), which a restart cannot wipe.

        Map<String, Object> response = new HashMap<>();
        response.put("token", newToken);
        response.put("username", user.getUsername());
        response.put("roles", expandRoles(user.getRoles()));

        log.info("Token refreshed for user {}", username);
        auditService.logAction("TOKEN_REFRESH", "Token refreshed for user: " + username);
        return response;
    }

    public void logout(String token) {
        try {
            String username = jwtUtils.getUserNameFromExpiredToken(token);
            jwtUtils.blacklistToken(token);
            mongoTemplate.updateFirst(Query.query(Criteria.where("username").is(username)),
                    new Update().max("tokensValidFrom", System.currentTimeMillis()), User.class);
            log.info("User {} logged out successfully", username);
            auditService.logAction("LOGOUT_SUCCESS", "User logged out: " + username);
        } catch (Exception e) {
            log.error("Logout failed: {}", e.getMessage());
            throw new IllegalArgumentException("Invalid token");
        }
    }

    public void registerInitialAdmin(String username, String password) {
        User existing = userRepository.findByUsername(username).orElse(null);
        if (existing == null) {
            UserService.rejectReservedUsername(username);
            User user = new User(username, encoder.encode(password), Set.of("ROLE_ADMIN"));
            user.setTokensValidFrom(System.currentTimeMillis());
            userRepository.save(user);
            log.info("Initial admin registered: {}", username);
            auditService.logAction("INITIAL_ADMIN_REGISTERED", "Initial admin registered: " + username);
        } else if (!encoder.matches(password, existing.getPassword())) {
            // config.admin.password env var is the source of truth for the admin password
            existing.setPassword(encoder.encode(password));
            userRepository.save(existing);
            log.info("Admin password synced from config for: {}", username);
            auditService.logAction("ADMIN_PASSWORD_SYNCED", "Admin password updated from config: " + username);
        }
    }
}
