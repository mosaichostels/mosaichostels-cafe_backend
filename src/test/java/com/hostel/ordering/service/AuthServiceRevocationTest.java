package com.hostel.ordering.service;

import com.hostel.ordering.model.User;
import com.hostel.ordering.repository.UserRepository;
import com.hostel.ordering.security.JwtUtils;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Covers the AuthService.refreshToken() call site of the revocation watermark check
 * (JwtUtils.isIssuedBeforeValidFrom), which JwtUtilsRevocationTest exercises only in
 * isolation.
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceRevocationTest {

    @Mock
    UserRepository userRepository;

    @Mock
    AuditService auditService;

    @Mock
    PasswordEncoder encoder;

    @Mock
    MongoTemplate mongoTemplate;

    AuthService authService;
    JwtUtils jwtUtils;
    String token;
    long issuedAt;

    @BeforeEach
    void setUp() {
        jwtUtils = new JwtUtils();
        ReflectionTestUtils.setField(jwtUtils, "jwtSecret", "01234567890123456789012345678901");
        ReflectionTestUtils.setField(jwtUtils, "jwtExpirationMs", 3600000L);
        ReflectionTestUtils.setField(jwtUtils, "refreshGraceMs", 31536000000L);

        authService = new AuthService();
        authService.userRepository = userRepository;
        authService.mongoTemplate = mongoTemplate;
        authService.auditService = auditService;
        authService.jwtUtils = jwtUtils;
        authService.roleHierarchy = com.hostel.ordering.config.SecurityConfig.roleHierarchy();

        Authentication authentication = new UsernamePasswordAuthenticationToken(
                new org.springframework.security.core.userdetails.User(
                        "alice", "password", List.of(new SimpleGrantedAuthority("ROLE_STAFF"))),
                null,
                List.of(new SimpleGrantedAuthority("ROLE_STAFF")));
        token = jwtUtils.generateJwtToken(authentication);
        issuedAt = jwtUtils.getIssuedAtMillisFromToken(token);
    }

    @Test
    void logout_raisesOnlyTheTokenWatermark() {
        long before = System.currentTimeMillis();

        authService.logout(token);

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).updateFirst(query.capture(), update.capture(), eq(User.class));
        assertEquals(new Document("username", "alice"), query.getValue().getQueryObject());
        Document changes = update.getValue().getUpdateObject();
        long watermark = changes.get("$max", Document.class).getLong("tokensValidFrom");
        assertEquals(new Document("$max", new Document("tokensValidFrom", watermark)), changes);
        assertTrue(watermark >= before && watermark <= System.currentTimeMillis());
        verifyNoInteractions(userRepository);
    }

    @Test
    void refreshToken_rejectsTokenIssuedBeforeLogoutWatermark() {
        User user = new User("alice", "hashed", Set.of("ROLE_STAFF"));
        user.setTokensValidFrom(issuedAt + 1);
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> authService.refreshToken(token));
        assertEquals("Token was revoked by logout", ex.getMessage());
    }

    @Test
    void registerInitialAdmin_savesTokenWatermarkForNewAdmin() {
        authService.encoder = encoder;
        when(userRepository.findByUsername("alice")).thenReturn(Optional.empty());
        when(encoder.encode("longenough")).thenReturn("enc");
        long before = System.currentTimeMillis();

        authService.registerInitialAdmin("alice", "longenough");

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        Long watermark = captor.getValue().getTokensValidFrom();
        assertNotNull(watermark);
        assertTrue(watermark >= before && watermark <= System.currentTimeMillis());
    }

    @ParameterizedTest
    @ValueSource(strings = {"system", "System", " SYSTEM "})
    void registerInitialAdmin_rejectsReservedUsername(String username) {
        authService.encoder = encoder;
        when(userRepository.findByUsername(username)).thenReturn(Optional.empty());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> authService.registerInitialAdmin(username, "longenough"));

        assertEquals("The username \"system\" is reserved", e.getMessage());
        verify(userRepository, never()).save(any());
    }

    @Test
    void refreshToken_succeedsWhenIssuedAtOrAfterWatermark() {
        User user = new User("alice", "hashed", Set.of("ROLE_STAFF"));
        user.setTokensValidFrom(issuedAt);
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));

        Map<String, Object> result = authService.refreshToken(token);

        assertEquals("alice", result.get("username"));
    }

    @Test
    void refreshToken_succeedsWhenNeverLoggedOut() {
        User user = new User("alice", "hashed", Set.of("ROLE_STAFF"));
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));

        Map<String, Object> result = authService.refreshToken(token);

        assertEquals("alice", result.get("username"));
    }

    @Test
    void refreshRolesIncludeAdminForSuperAdmin() {
        User user = new User("alice", "hashed", Set.of("ROLE_SUPERADMIN"));
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));

        @SuppressWarnings("unchecked")
        List<String> roles = (List<String>) authService.refreshToken(token).get("roles");

        assertEquals(Set.of("ROLE_SUPERADMIN", "ROLE_ADMIN"), Set.copyOf(roles));
        assertEquals(roles.size(), Set.copyOf(roles).size());
    }

    @Test
    void refreshRolesUnchangedForAdmin() {
        User user = new User("alice", "hashed", Set.of("ROLE_ADMIN"));
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));

        assertEquals(List.of("ROLE_ADMIN"), authService.refreshToken(token).get("roles"));
    }

    @Test
    void refreshRolesNormaliseLegacyUnprefixedRoles() {
        assertRefreshRoles(Set.of("SUPERADMIN"), Set.of("ROLE_SUPERADMIN", "ROLE_ADMIN"));
        assertRefreshRoles(Set.of("ROLE_ADMIN"), Set.of("ROLE_ADMIN"));
        assertRefreshRoles(Set.of("staff"), Set.of("ROLE_STAFF"));
        // legacy and prefixed forms of the same role collapse to one entry
        assertRefreshRoles(Set.of("ADMIN", "ROLE_ADMIN"), Set.of("ROLE_ADMIN"));
    }

    @SuppressWarnings("unchecked")
    private void assertRefreshRoles(Set<String> stored, Set<String> expected) {
        org.mockito.Mockito.reset(userRepository);
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(new User("alice", "hashed", stored)));
        List<String> roles = (List<String>) authService.refreshToken(token).get("roles");
        assertEquals(expected, Set.copyOf(roles));
        assertEquals(roles.size(), Set.copyOf(roles).size());
    }

    @Test
    void loginRolesIncludeAdminForSuperAdmin() {
        assertLoginRoles(Set.of("ROLE_SUPERADMIN"), Set.of("ROLE_SUPERADMIN", "ROLE_ADMIN"));
    }

    @Test
    void adminLoginRolesUnchanged() {
        assertLoginRoles(Set.of("ROLE_ADMIN"), Set.of("ROLE_ADMIN"));
    }

    @SuppressWarnings("unchecked")
    private void assertLoginRoles(Set<String> stored, Set<String> expected) {
        org.springframework.security.authentication.AuthenticationManager am =
                org.mockito.Mockito.mock(org.springframework.security.authentication.AuthenticationManager.class);
        List<SimpleGrantedAuthority> auths = stored.stream().map(SimpleGrantedAuthority::new).toList();
        Authentication a = new UsernamePasswordAuthenticationToken(
                new org.springframework.security.core.userdetails.User("alice", "pw", auths), null, auths);
        when(am.authenticate(org.mockito.ArgumentMatchers.any())).thenReturn(a);
        authService.authenticationManager = am;

        List<String> roles = (List<String>) authService.login("alice", "pw").get("roles");

        assertEquals(expected, Set.copyOf(roles));
        assertEquals(expected.size(), roles.size());
    }
}
