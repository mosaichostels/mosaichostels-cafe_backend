package com.hostel.ordering.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.MULTIPART_FORM_DATA;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.hostel.ordering.config.RateLimitFilter;
import com.hostel.ordering.config.SecurityConfig;
import com.hostel.ordering.controller.AppVersionController;
import com.hostel.ordering.controller.AuditController;
import com.hostel.ordering.controller.AuthController;
import com.hostel.ordering.controller.CleaningListController;
import com.hostel.ordering.controller.ConfigController;
import com.hostel.ordering.controller.HealthController;
import com.hostel.ordering.controller.MenuItemController;
import com.hostel.ordering.controller.OrderController;
import com.hostel.ordering.controller.OtherEssentialController;
import com.hostel.ordering.controller.ScheduleController;
import com.hostel.ordering.controller.UserController;
import com.hostel.ordering.controller.WashroomController;
import com.hostel.ordering.housekeeping.WashroomItem;
import com.hostel.ordering.housekeeping.WashroomItemRepository;
import com.hostel.ordering.housekeeping.WashroomPhotoStore;
import com.hostel.ordering.housekeeping.WashroomService;
import com.hostel.ordering.model.Order;
import com.hostel.ordering.model.User;
import com.hostel.ordering.pms.Cached;
import com.hostel.ordering.pms.EzeeGateway;
import com.hostel.ordering.pms.PmsCache;
import com.hostel.ordering.pms.PmsFlags;
import com.hostel.ordering.pms.PmsHousekeepingController;
import com.hostel.ordering.pms.PmsHousekeepingService;
import com.hostel.ordering.pms.PmsHousekeepingWorkflowController;
import com.hostel.ordering.pms.PmsHousekeepingWorkflowService;
import com.hostel.ordering.pms.PmsProperties;
import com.hostel.ordering.pms.PmsRateLimiter;
import com.hostel.ordering.pms.PmsStatusController;
import com.hostel.ordering.pms.PmsUnconfirmedController;
import com.hostel.ordering.pms.PmsWriteGuard;
import com.hostel.ordering.pms.dto.CleaningTaskList;
import com.hostel.ordering.repository.UserRepository;
import com.hostel.ordering.service.AuditService;
import com.hostel.ordering.service.AuthService;
import com.hostel.ordering.service.CategoryService;
import com.hostel.ordering.service.CleaningListService;
import com.hostel.ordering.service.CleaningNotifier;
import com.hostel.ordering.service.ConfirmTokenService;
import com.hostel.ordering.service.DormitoryService;
import com.hostel.ordering.service.MenuItemService;
import com.hostel.ordering.service.OrderService;
import com.hostel.ordering.service.OrderStatusService;
import com.hostel.ordering.service.OtherEssentialService;
import com.hostel.ordering.service.ScheduleService;
import com.hostel.ordering.service.UserService;
import jakarta.servlet.MultipartConfigElement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.web.servlet.MultipartAutoConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartResolver;

@WebMvcTest({OrderController.class, CleaningListController.class, ScheduleController.class,
        PmsHousekeepingController.class, PmsHousekeepingWorkflowController.class, PmsUnconfirmedController.class,
        PmsStatusController.class,
        UserController.class, AuthController.class, AuditController.class, ConfigController.class,
        MenuItemController.class, OtherEssentialController.class, HealthController.class, AppVersionController.class,
        WashroomController.class})
@ImportAutoConfiguration(MultipartAutoConfiguration.class)
@Import({SecurityConfig.class, RateLimitFilter.class, UserDetailsServiceImpl.class})
class RoleMatrixTest {

    private static final String TOKEN = "test-session";
    private static final String USERNAME = "matrix-user";
    private static final String DATE = "2026-11-13";

    @Autowired MockMvc mvc;
    @Autowired MultipartConfigElement multipartConfig;
    @MockitoBean(name = "multipartResolver") MultipartResolver multipartResolver;
    @MockitoBean WashroomService washrooms;
    @MockitoBean WashroomItemRepository washroomItems;
    @MockitoBean WashroomPhotoStore washroomPhotos;
    @MockitoBean JwtUtils jwtUtils;
    @MockitoBean UserRepository users;
    @MockitoBean UserService userService;
    @MockitoBean AuthService authService;
    @MockitoBean LoginThrottle loginThrottle;
    @MockitoBean AuditService auditService;
    @MockitoBean ConfirmTokenService confirmTokenService;
    @MockitoBean OrderService orderService;
    @MockitoBean CleaningListService cleaningList;
    @MockitoBean ScheduleService schedule;
    @MockitoBean CleaningNotifier notifier;
    @MockitoBean PmsHousekeepingService rooms;
    @MockitoBean PmsHousekeepingWorkflowService cleaningTasks;
    @MockitoBean PmsWriteGuard writeGuard;
    @MockitoBean PmsProperties pmsProperties;
    @MockitoBean PmsFlags pmsFlags;
    @MockitoBean PmsCache pmsCache;
    @MockitoBean EzeeGateway ezeeGateway;
    @MockitoBean PmsRateLimiter pmsRateLimiter;
    @MockitoBean CategoryService categoryService;
    @MockitoBean DormitoryService dormitoryService;
    @MockitoBean OrderStatusService orderStatusService;
    @MockitoBean MenuItemService menuItemService;
    @MockitoBean OtherEssentialService otherEssentialService;

    @BeforeEach
    void setUp() {
        when(orderService.createOrder(any(), any(), any())).thenReturn(new Order());
        when(orderService.getOrder("o1")).thenReturn(new Order());
        when(orderService.updateOrderStatus("o1", "DELIVERED", USERNAME, 0L)).thenReturn(new Order());
        when(orderService.postChargeForOrder("o1", "101", "1", null, USERNAME, false)).thenReturn(new Order());
        when(rooms.rooms()).thenReturn(new Cached<>(List.of(), 0L, false));
        when(cleaningTasks.tasks(null)).thenReturn(new CleaningTaskList(List.of(), List.of(), 0L, false));
        when(cleaningList.done("b1", USERNAME)).thenReturn(new CleaningListService.DoneResult(true, null, null));
        when(cleaningList.submit(List.of(), USERNAME, null, null))
                .thenReturn(new CleaningListService.SubmitResult(0, 0));
        when(cleaningList.remove("b1")).thenReturn(true);
        when(schedule.tick(DATE, "sweep", "ONCE", USERNAME)).thenReturn(new ScheduleService.TickResult(true, USERNAME));
        when(schedule.confirm(DATE, "sweep", "ONCE", USERNAME)).thenReturn(true);
    }

    @Test
    void housekeepingGetsCleaningAndOwnAccountRoutes() throws Exception {
        User user = authenticate("HOUSEKEEPING");
        when(userService.updateFcmTokenByUsername(USERNAME, "device-token")).thenReturn(user);
        when(authService.login(USERNAME, "password")).thenReturn(Map.of("username", USERNAME));
        when(authService.refreshToken(TOKEN)).thenReturn(Map.of("username", USERNAME));

        expect(200, cleaningRoutes());
        expect(200,
                post("/users/me/register-fcm").contentType(APPLICATION_JSON).content("""
                        {"fcmToken":"device-token","username":"someone-else"}
                        """),
                post("/auth/login").contentType(APPLICATION_JSON).content("""
                        {"username":"matrix-user","password":"password"}
                        """),
                post("/auth/refresh"));

        verify(userService).updateFcmTokenByUsername(USERNAME, "device-token");
        verify(authService).login(USERNAME, "password");
        verify(authService).refreshToken(TOKEN);
    }

    @Test
    void housekeepingGets403OnStaffRoutes() throws Exception {
        authenticate("ROLE_HOUSEKEEPING");
        String catalogItem = """
                {"name":"Test item","category":"Test category","price":10,"available":true}
                """;

        expect(403, orderRoutes());
        expect(403, adminRoutes());
        expect(403, submitList(), delete("/cleaning-list/b1"), get("/users"), get("/audit"), get("/pms/status"));
        expect(403,
                post("/menu-items").contentType(APPLICATION_JSON).content(catalogItem),
                put("/menu-items/m1").contentType(APPLICATION_JSON).content(catalogItem),
                delete("/menu-items/m1"),
                post("/other-essentials").contentType(APPLICATION_JSON).content(catalogItem),
                put("/other-essentials/e1").contentType(APPLICATION_JSON).content(catalogItem),
                delete("/other-essentials/e1"));
        expect(403,
                post("/config/categories").contentType(APPLICATION_JSON).content("{}"),
                put("/config/categories/c1").contentType(APPLICATION_JSON).content("{}"),
                delete("/config/categories/c1"),
                post("/config/dormitories").contentType(APPLICATION_JSON).content("{}"),
                put("/config/dormitories/d1").contentType(APPLICATION_JSON).content("{}"),
                delete("/config/dormitories/d1"),
                post("/config/statuses").contentType(APPLICATION_JSON).content("{}"),
                delete("/config/statuses/s1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_KITCHEN", "ROLE_STAFF"})
    void kitchenAndLegacyStaffCanWorkOrders(String role) throws Exception {
        authenticate(role);
        expect(200, orderRoutes());
        expect(201, createOrder());
        expect(403, cleaningRoutes());
        expect(403, adminRoutes());
        expect(403, submitList(), delete("/cleaning-list/b1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_ADMIN", "ROLE_SUPERADMIN"})
    void adminAndSuperAdminCanManageOrdersAndCleaning(String role) throws Exception {
        authenticate(role);
        expect(200, orderRoutes());
        expect(201, createOrder());
        expect(200, cleaningRoutes());
        expect(200, adminRoutes());
        expect(200, submitList());
        expect(204, delete("/cleaning-list/b1"));
        expect(404, post("/pms/housekeeping/rooms/101/status"), get("/pms/reconcile/charges"));
    }

    @Test
    void guestsCanStillPlaceOrdersAndReadPublicCatalog() throws Exception {
        mvc.perform(createOrder()).andExpect(status().isCreated());
        mvc.perform(get("/menu-items")).andExpect(status().isOk());
        mvc.perform(get("/other-essentials")).andExpect(status().isOk());
        mvc.perform(get("/config")).andExpect(status().isOk());
        mvc.perform(get("/health")).andExpect(status().isOk());
    }

    @Test
    void housekeepingCanReadAndMarkDoneButCannotManageWashrooms() throws Exception {
        authenticate("HOUSEKEEPING");
        WashroomItem item = stubWashroomPhoto();
        when(washrooms.markDone("w1", new byte[] {1}, USERNAME)).thenReturn(item);

        expect(200, get("/washrooms"), get("/washrooms/w1/photo"), washroomDone());
        expect(403, post("/washrooms/w1/verify"), washroomReject(), delete("/washrooms/w1"));
    }

    @Test
    void adminMarkDoneForbidden() throws Exception {
        authenticate("ADMIN");
        expect(403, washroomDone());
        verifyNoInteractions(washrooms);
    }

    @Test
    void superadminMarkDoneForbidden() throws Exception {
        authenticate("SUPERADMIN");
        expect(403, washroomDone());
        verifyNoInteractions(washrooms);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "SUPERADMIN"})
    void adminsCanReadAndManageWashrooms(String role) throws Exception {
        authenticate(role);
        WashroomItem item = stubWashroomPhoto();
        when(washrooms.verify("w1", USERNAME)).thenReturn(item);
        when(washrooms.reject("w1", "Try again", USERNAME)).thenReturn(item);
        expect(200, get("/washrooms"), get("/washrooms/w1/photo"), post("/washrooms/w1/verify"), washroomReject());
        expect(204, delete("/washrooms/w1"));
    }

    @Test
    void kitchenForbiddenEverywhere() throws Exception {
        authenticate("KITCHEN");
        expect(403, get("/washrooms"), get("/washrooms/w1/photo"), washroomDone(),
                post("/washrooms/w1/verify"), washroomReject(), delete("/washrooms/w1"));
        verifyNoInteractions(washrooms, washroomItems, washroomPhotos);
    }

    @Test
    void anonymousCannotReadWashroomPhotos() throws Exception {
        mvc.perform(get("/washrooms/w1/photo")).andExpect(status().isUnauthorized());
        verifyNoInteractions(washroomItems, washroomPhotos);
    }

    @Test
    void multipartResolverFailureBeforeControllerReturnsJson413() throws Exception {
        authenticate("HOUSEKEEPING");
        when(multipartResolver.isMultipart(any())).thenReturn(true);
        when(multipartResolver.resolveMultipart(any())).thenThrow(new MaxUploadSizeExceededException(1_048_576));

        mvc.perform(post("/washrooms/w1/done").contentType(MULTIPART_FORM_DATA)
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(content().contentTypeCompatibleWith(APPLICATION_JSON))
                .andExpect(jsonPath("$.message").isNotEmpty());
        verifyNoInteractions(washrooms, washroomPhotos);
    }

    @Test
    void multipartLimitsAreOneMbPerFileAndTwoMbPerRequest() {
        assertEquals(1_048_576, multipartConfig.getMaxFileSize());
        assertEquals(2_097_152, multipartConfig.getMaxRequestSize());
    }

    private WashroomItem stubWashroomPhoto() {
        WashroomItem item = new WashroomItem();
        item.setId("w1");
        item.setPhotoId("p1");
        when(washroomItems.findById("w1")).thenReturn(Optional.of(item));
        when(washroomPhotos.load("p1")).thenReturn(
                Optional.of(new WashroomPhotoStore.StoredPhoto(new byte[] {1}, "image/jpeg")));
        return item;
    }

    private static MockHttpServletRequestBuilder washroomDone() {
        return multipart("/washrooms/w1/done").file(new MockMultipartFile("photo", new byte[] {1}));
    }

    private static MockHttpServletRequestBuilder washroomReject() {
        return post("/washrooms/w1/reject").contentType(APPLICATION_JSON).content("""
                {"reason":"Try again"}
                """);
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

    private static MockHttpServletRequestBuilder[] cleaningRoutes() {
        return new MockHttpServletRequestBuilder[] {
                get("/pms/cleaning-tasks"), get("/pms/housekeeping/rooms"),
                get("/cleaning-list"), post("/cleaning-list/b1/done"),
                get("/schedule/days").param("from", DATE).param("to", DATE),
                post("/schedule/days/{date}/ticks", DATE).contentType(APPLICATION_JSON)
                        .content("""
                                {"taskKey":"sweep","slot":"ONCE"}
                                """)
        };
    }

    private static MockHttpServletRequestBuilder[] adminRoutes() {
        return new MockHttpServletRequestBuilder[] {
                get("/pms/unconfirmed"), get("/orders/o1/ezee-candidates"), delete("/orders/o1"),
                post("/orders/o1/chargepost").contentType(APPLICATION_JSON).content("""
                        {"room":"101","folio":"1"}
                        """),
                post("/schedule/days/{date}/ticks/sweep/ONCE/confirm", DATE)
        };
    }

    private static MockHttpServletRequestBuilder submitList() {
        return post("/cleaning-list").contentType(APPLICATION_JSON).content("""
                {"beds":[]}
                """);
    }

    private static MockHttpServletRequestBuilder createOrder() {
        return post("/orders").contentType(APPLICATION_JSON).content("""
                {"bookingName":"Guest","dormitory":"Dorm 1","items":[{}]}
                """);
    }
}
