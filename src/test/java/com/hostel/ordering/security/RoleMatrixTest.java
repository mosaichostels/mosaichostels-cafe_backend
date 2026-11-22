package com.hostel.ordering.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import com.hostel.ordering.config.SecurityConfig;
import com.hostel.ordering.controller.OrderController;
import com.hostel.ordering.dto.CreateOrderRequest;
import com.hostel.ordering.pms.PmsUnconfirmedController;
import com.hostel.ordering.pms.PmsWriteGuard;
import com.hostel.ordering.service.AuditService;
import com.hostel.ordering.service.ConfirmTokenService;
import com.hostel.ordering.service.OrderService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/** Role by route matrix for the staff-facing endpoints. A route is "allowed" when the method security check does not refuse it. */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = RoleMatrixTest.Cfg.class)
class RoleMatrixTest {

    @Configuration
    @EnableMethodSecurity
    static class Cfg {
        @Bean
        static RoleHierarchy roleHierarchy() {
            return SecurityConfig.roleHierarchy();
        }

        @Bean
        OrderController orders() {
            return new OrderController(mock(OrderService.class), mock(AuditService.class), mock(ConfirmTokenService.class));
        }

        @Bean
        PmsUnconfirmedController unconfirmed() {
            return new PmsUnconfirmedController(mock(PmsWriteGuard.class));
        }
    }

    @Autowired OrderController orders;
    @Autowired PmsUnconfirmedController unconfirmed;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static boolean allowed(Runnable call) {
        try {
            call.run();
            return true;
        } catch (AccessDeniedException e) {
            return false;
        }
    }

    private Map<String, Runnable> routes() {
        Map<String, Runnable> m = new LinkedHashMap<>();
        m.put("POST /orders", () -> orders.createOrder(new CreateOrderRequest(), null, null));
        m.put("GET /orders", () -> orders.getAllOrders(null, null, null, null, null, null, "createdAt_desc"));
        m.put("GET /orders/{id}", () -> orders.getOrder("x"));
        m.put("PUT /orders/{id}/status", () -> orders.updateOrderStatus("x",
                new com.hostel.ordering.dto.StatusUpdateRequest("DELIVERED", null), null, null));
        m.put("GET /pms/unconfirmed", () -> unconfirmed.list());
        return m;
    }

    private void expect(String role, String... allowedRoutes) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("u", "p", role));
        java.util.Set<String> ok = new java.util.HashSet<>(java.util.Arrays.asList(allowedRoutes));
        ok.add("POST /orders"); // guest ordering is open to every role
        routes().forEach((name, call) -> assertEquals(ok.contains(name), allowed(call), role + " " + name));
    }

    private static final String[] ORDER_AND_PUSH = {"GET /orders", "GET /orders/{id}", "PUT /orders/{id}/status"};
    private static final String[] ADMIN_ONLY = {"GET /pms/unconfirmed"};

    @Test
    void kitchenGetsOrdersAndPushOnly() {
        expect("ROLE_KITCHEN", ORDER_AND_PUSH);
    }

    @Test
    void adminAndSuperAdminGetEverything() {
        expect("ROLE_ADMIN", concat(ORDER_AND_PUSH, ADMIN_ONLY));
        expect("ROLE_SUPERADMIN", concat(ORDER_AND_PUSH, ADMIN_ONLY));
    }

    @Test
    void legacyStaffRoleKeepsOrdersAndPushButHasNoPms() {
        expect("ROLE_STAFF", ORDER_AND_PUSH);
    }

    @Test
    void guestsCanStillPlaceOrdersWithoutLoggingIn() {
        SecurityContextHolder.clearContext();
        assertEquals(true, allowedWithoutLogin(() -> orders.createOrder(new CreateOrderRequest(), null, null)));
    }

    private static String[] concat(String[]... parts) {
        return java.util.Arrays.stream(parts).flatMap(java.util.Arrays::stream).toArray(String[]::new);
    }

    private static boolean allowedWithoutLogin(Runnable call) {
        try {
            call.run();
            return true;
        } catch (AccessDeniedException | org.springframework.security.authentication.AuthenticationCredentialsNotFoundException e) {
            return false;
        }
    }
}
