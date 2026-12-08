package com.hostel.ordering.security;

import com.hostel.ordering.model.User;
import com.hostel.ordering.repository.UserRepository;
import com.hostel.ordering.service.AuditService;
import com.hostel.ordering.service.UserService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the AuthTokenFilter.doFilterInternal() call site of the revocation watermark
 * check (JwtUtils.isIssuedBeforeValidFrom), which JwtUtilsRevocationTest exercises only
 * in isolation.
 */
@ExtendWith(MockitoExtension.class)
class AuthTokenFilterTest {

    private static final String TEST_SIGNING_KEY = "01234567890123456789012345678901";

    @Mock
    UserDetailsService userDetailsService;

    @Mock
    HttpServletRequest request;

    @Mock
    HttpServletResponse response;

    @Mock
    FilterChain filterChain;

    @Mock UserRepository userRepository;
    @Mock AuditService auditService;
    @Mock PasswordEncoder encoder;
    @InjectMocks UserService userService;

    AuthTokenFilter filter;
    JwtUtils jwtUtils;
    String token;
    long issuedAt;

    @BeforeEach
    void setUp() {
        jwtUtils = new JwtUtils();
        ReflectionTestUtils.setField(jwtUtils, "jwtSecret", TEST_SIGNING_KEY);
        ReflectionTestUtils.setField(jwtUtils, "jwtExpirationMs", 3600000L);

        filter = new AuthTokenFilter();
        ReflectionTestUtils.setField(filter, "jwtUtils", jwtUtils);
        ReflectionTestUtils.setField(filter, "userDetailsService", userDetailsService);

        Authentication authentication = new UsernamePasswordAuthenticationToken(
                new org.springframework.security.core.userdetails.User(
                        "alice", "password", List.of(new SimpleGrantedAuthority("ROLE_STAFF"))),
                null,
                List.of(new SimpleGrantedAuthority("ROLE_STAFF")));
        token = jwtUtils.generateJwtToken(authentication);
        issuedAt = jwtUtils.getIssuedAtMillisFromToken(token);

        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void doFilterInternal_rejectsTokenIssuedBeforeLogoutWatermark() throws Exception {
        User user = new User("alice", "hashed", Set.of("ROLE_STAFF"));
        user.setTokensValidFrom(issuedAt + 1);
        AuthUserDetails userDetails = new AuthUserDetails(user, List.of(new SimpleGrantedAuthority("ROLE_STAFF")));
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(userDetails);

        filter.doFilterInternal(request, response, filterChain);

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        verify(filterChain, times(1)).doFilter(request, response);
    }

    @Test
    void doFilterInternal_rejectsTokenIssuedBeforeUsernameWasReused() throws Exception {
        long previousIssueTime = issuedAt - 60_000;
        String previousToken = Jwts.builder()
                .setSubject("alice")
                .setIssuedAt(new Date(previousIssueTime))
                .claim("iatMs", previousIssueTime)
                .setExpiration(new Date(issuedAt + 3_600_000))
                .signWith(Keys.hmacShaKeyFor(TEST_SIGNING_KEY.getBytes(StandardCharsets.UTF_8)))
                .compact();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.empty());
        when(userRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(encoder.encode("longenough")).thenReturn("hashed");
        User user = userService.createUser("alice", "longenough", Set.of("ROLE_ADMIN"));
        when(userDetailsService.loadUserByUsername("alice"))
                .thenReturn(new AuthUserDetails(user, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        when(request.getHeader("Authorization")).thenReturn("Bearer " + previousToken);

        filter.doFilterInternal(request, response, filterChain);

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        verify(filterChain, times(1)).doFilter(request, response);
    }

    @Test
    void doFilterInternal_acceptsTokenIssuedAtOrAfterWatermark() throws Exception {
        User user = new User("alice", "hashed", Set.of("ROLE_STAFF"));
        user.setTokensValidFrom(issuedAt);
        AuthUserDetails userDetails = new AuthUserDetails(user, List.of(new SimpleGrantedAuthority("ROLE_STAFF")));
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(userDetails);

        filter.doFilterInternal(request, response, filterChain);

        assertNotNull(SecurityContextHolder.getContext().getAuthentication());
        verify(filterChain, times(1)).doFilter(request, response);
    }

    @Test
    void doFilterInternal_acceptsTokenWhenNeverLoggedOut() throws Exception {
        User user = new User("alice", "hashed", Set.of("ROLE_STAFF"));
        AuthUserDetails userDetails = new AuthUserDetails(user, List.of(new SimpleGrantedAuthority("ROLE_STAFF")));
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(userDetails);

        filter.doFilterInternal(request, response, filterChain);

        assertNotNull(SecurityContextHolder.getContext().getAuthentication());
        verify(filterChain, times(1)).doFilter(request, response);
    }
}
