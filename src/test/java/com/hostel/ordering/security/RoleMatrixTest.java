package com.hostel.ordering.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.hostel.ordering.config.ClockConfig;
import com.hostel.ordering.config.RateLimitFilter;
import com.hostel.ordering.config.SecurityConfig;
import com.hostel.ordering.controller.AppVersionController;
import com.hostel.ordering.controller.AuditController;
import com.hostel.ordering.controller.AuthController;
import com.hostel.ordering.controller.ConfigController;
import com.hostel.ordering.controller.HealthController;
import com.hostel.ordering.controller.MenuItemController;
import com.hostel.ordering.controller.OrderController;
import com.hostel.ordering.controller.OtherEssentialController;
import com.hostel.ordering.controller.UserController;
import com.hostel.ordering.model.KitchenHours;
import com.hostel.ordering.model.Order;
import com.hostel.ordering.model.User;
import com.hostel.ordering.pms.EzeeGateway;
import com.hostel.ordering.pms.PmsCache;
import com.hostel.ordering.pms.PmsFlags;
import com.hostel.ordering.pms.PmsProperties;
import com.hostel.ordering.pms.PmsRateLimiter;
import com.hostel.ordering.pms.PmsStatusController;
import com.hostel.ordering.pms.PmsUnconfirmedController;
import com.hostel.ordering.pms.PmsWriteGuard;
import com.hostel.ordering.repository.KitchenHoursRepository;
import com.hostel.ordering.repository.UserRepository;
import com.hostel.ordering.service.AuditService;
import com.hostel.ordering.service.AuthService;
import com.hostel.ordering.service.CategoryService;
import com.hostel.ordering.service.ConfirmTokenService;
import com.hostel.ordering.service.DormitoryService;
import com.hostel.ordering.service.KitchenHoursService;
import com.hostel.ordering.service.MenuItemService;
import com.hostel.ordering.service.OrderService;
import com.hostel.ordering.service.OrderStatusService;
import com.hostel.ordering.service.OtherEssentialService;
import com.hostel.ordering.service.UserService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest({OrderController.class, PmsUnconfirmedController.class,
        PmsStatusController.class,
        UserController.class, AuthController.class, AuditController.class, ConfigController.class,
        MenuItemController.class, OtherEssentialController.class, HealthController.class, AppVersionController.class})
@Import({SecurityConfig.class, RateLimitFilter.class, UserDetailsServiceImpl.class,
        KitchenHoursService.class, ClockConfig.class})
class RoleMatrixTest {

    private static final String TOKEN = "test-session";
    private static final String USERNAME = "matrix-user";

    @Autowired MockMvc mvc;
    @MockitoBean JwtUtils jwtUtils;
    @MockitoBean UserRepository users;
    @MockitoBean UserService userService;
    @MockitoBean AuthService authService;
    @MockitoBean LoginThrottle loginThrottle;
    @MockitoBean AuditService auditService;
    @MockitoBean ConfirmTokenService confirmTokenService;
    @MockitoBean OrderService orderService;
    @MockitoBean PmsWriteGuard writeGuard;
    @MockitoBean PmsProperties pmsProperties;
    @MockitoBean PmsFlags pmsFlags;
    @MockitoBean PmsCache pmsCache;
    @MockitoBean EzeeGateway ezeeGateway;
    @MockitoBean PmsRateLimiter pmsRateLimiter;
    @MockitoBean CategoryService categoryService;
    @MockitoBean KitchenHoursRepository kitchenHoursRepository;
    @MockitoBean DormitoryService dormitoryService;
    @MockitoBean OrderStatusService orderStatusService;
    @MockitoBean MenuItemService menuItemService;
    @MockitoBean OtherEssentialService otherEssentialService;

    @BeforeEach
    void setUp() {
        when(orderService.createOrder(any(), any(), any(), anyBoolean())).thenReturn(new Order());
        when(orderService.getOrder("o1")).thenReturn(new Order());
        when(orderService.updateOrderStatus("o1", "DELIVERED", USERNAME, 0L)).thenReturn(new Order());
        when(orderService.postChargeForOrder("o1", "101", "1", null, USERNAME, false)).thenReturn(new Order());

    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_KITCHEN", "ROLE_STAFF"})
    void kitchenAndLegacyStaffCanWorkOrders(String role) throws Exception {
        authenticate(role);
        expect(200, orderRoutes());
        expect(201, createOrder());
        verify(orderService).createOrder(any(), eq(USERNAME), eq(null), eq(true), eq(false));
        expect(403, updateKitchenHours("""
                {"enabled":false}
                """));
        expect(403, adminRoutes());
    }

    @Test
    void generalCanPlaceStaffOrdersButNotWorkThem() throws Exception {
        authenticate("ROLE_GENERAL");
        expect(201, createOrder());
        verify(orderService).createOrder(any(), eq(USERNAME), eq(null), eq(true), eq(false));
        expect(403, orderRoutes());
        expect(403, adminRoutes());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_ADMIN", "ROLE_SUPERADMIN"})
    void adminAndSuperAdminCanManageOrders(String role) throws Exception {
        authenticate(role);
        expect(200, orderRoutes());
        expect(201, createOrder());
        verify(orderService).createOrder(any(), eq(USERNAME), eq(null), eq(true), eq(true));
        expect(200, adminRoutes());
        expect(404, get("/pms/reconcile/charges"));
    }

    @Test
    void guestsCanStillPlaceOrdersAndReadPublicCatalog() throws Exception {
        mvc.perform(createOrder()).andExpect(status().isCreated());
        verify(orderService).createOrder(any(), eq("GUEST"), eq(null), eq(false), eq(false));
        mvc.perform(get("/menu-items")).andExpect(status().isOk());
        mvc.perform(get("/other-essentials")).andExpect(status().isOk());
        mvc.perform(get("/config")).andExpect(status().isOk())
                .andExpect(jsonPath("$.kitchenHours.enabled").value(false))
                .andExpect(jsonPath("$.kitchenHours.open").value(nullValue()))
                .andExpect(jsonPath("$.kitchenHours.close").value(nullValue()))
                .andExpect(jsonPath("$.kitchenHours.openNow").value(true));
        mvc.perform(get("/health")).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "SUPERADMIN"})
    void adminCanUpdateKitchenHoursAndGetsTheSameShapeAsPublicConfig(String role) throws Exception {
        authenticate(role);
        KitchenHours saved = new KitchenHours("kitchen-hours", true, "18:00", "02:00");
        when(kitchenHoursRepository.save(saved)).thenReturn(saved);
        mvc.perform(updateKitchenHours("""
                {"enabled":true,"open":"18:00","close":"02:00"}
                """).header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.open").value("18:00"))
                .andExpect(jsonPath("$.close").value("02:00"))
                .andExpect(jsonPath("$.openNow").isBoolean());

        verify(auditService).logAction(eq("KITCHEN_HOURS_UPDATED"), startsWith("Updated kitchen hours"));
        when(kitchenHoursRepository.findById("kitchen-hours")).thenReturn(Optional.of(saved));
        mvc.perform(get("/config")).andExpect(status().isOk())
                .andExpect(jsonPath("$.kitchenHours.enabled").value(true))
                .andExpect(jsonPath("$.kitchenHours.open").value("18:00"))
                .andExpect(jsonPath("$.kitchenHours.close").value("02:00"))
                .andExpect(jsonPath("$.kitchenHours.openNow").isBoolean());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        """
        {"enabled":true,"open":"9:00","close":"17:00"}
        """,
        """
        {"enabled":true,"open":"09:00","close":"09:00"}
        """,
        """
        {"enabled":true,"open":"09:00"}
        """,
        """
        {"enabled":false,"close":"24:00"}
        """,
        """
        {"open":"09:00","close":"17:00"}
        """,
        "{"
    })
    void invalidKitchenHoursReturn400(String body) throws Exception {
        authenticate("ADMIN");

        mvc.perform(updateKitchenHours(body).header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());
        verifyNoInteractions(auditService);
    }

    @Test
    void disablingKitchenHoursPreservesOmittedTimes() throws Exception {
        authenticate("ADMIN");
        KitchenHours enabled = new KitchenHours("kitchen-hours", true, "18:00", "02:00");
        KitchenHours disabled = new KitchenHours("kitchen-hours", false, "18:00", "02:00");
        when(kitchenHoursRepository.findById("kitchen-hours")).thenReturn(Optional.of(enabled));
        when(kitchenHoursRepository.save(disabled)).thenReturn(disabled);

        mvc.perform(updateKitchenHours("""
                {"enabled":false}
                """).header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.open").value("18:00"))
                .andExpect(jsonPath("$.close").value("02:00"))
                .andExpect(jsonPath("$.openNow").value(true));
        verify(kitchenHoursRepository).save(disabled);
    }

    private User authenticate(String role) {
        User user = new User(USERNAME, "unused", Set.of(role));
        user.setId("u1");
        when(users.findByUsername(USERNAME)).thenReturn(Optional.of(user));
        when(jwtUtils.validateJwtToken(TOKEN)).thenReturn(true);
        when(jwtUtils.getUserNameFromJwtToken(TOKEN)).thenReturn(USERNAME);
        return user;
    }

    private void expect(int expectedStatus, MockHttpServletRequestBuilder... requests) throws Exception {
        for (var request : requests) {
            mvc.perform(request.header("Authorization", "Bearer " + TOKEN)).andExpect(status().is(expectedStatus));
        }
    }

    private static MockHttpServletRequestBuilder[] orderRoutes() {
        return new MockHttpServletRequestBuilder[] {
                get("/orders"), get("/orders/o1"),
                put("/orders/o1/status").contentType(APPLICATION_JSON)
                        .content("""
                                {"status":"DELIVERED","expectedVersion":0}
                                """)
        };
    }

    private static MockHttpServletRequestBuilder[] adminRoutes() {
        return new MockHttpServletRequestBuilder[] {
                get("/pms/unconfirmed"), get("/orders/o1/ezee-candidates"), delete("/orders/o1"),
                post("/orders/o1/chargepost").contentType(APPLICATION_JSON).content("""
                        {"room":"101","folio":"1"}
                        """)
        };
    }

    private static MockHttpServletRequestBuilder updateKitchenHours(String body) {
        return put("/config/kitchen-hours").contentType(APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder createOrder() {
        return post("/orders").contentType(APPLICATION_JSON).content("""
                {"bookingName":"Guest","dormitory":"Dorm 1","items":[{}]}
                """);
    }
}
