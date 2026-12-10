package com.hostel.ordering.controller;

import com.hostel.ordering.config.SecurityConfig;
import com.hostel.ordering.dto.InventoryEntryRequest;
import com.hostel.ordering.dto.InventoryHistory;
import com.hostel.ordering.dto.InventoryRow;
import com.hostel.ordering.exception.GlobalExceptionHandler;
import com.hostel.ordering.model.InventoryEntry;
import com.hostel.ordering.service.InventoryService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitConfig(InventoryControllerTest.Config.class)
class InventoryControllerTest {
    private static final InventoryEntryRequest COUNT = new InventoryEntryRequest("tea", "COUNT", 3, null);
    private static final String COUNT_JSON = """
            {"itemId":"tea","kind":"COUNT","quantity":3}
            """;

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean
        static RoleHierarchy roleHierarchy() {
            return SecurityConfig.roleHierarchy();
        }

        @Bean
        InventoryService inventoryService() {
            return mock(InventoryService.class);
        }

        @Bean
        InventoryController inventoryController(InventoryService service) {
            return new InventoryController(service);
        }
    }

    @Autowired
    private InventoryController controller;

    @Autowired
    private InventoryService service;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        reset(service);
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_KITCHEN", "ROLE_STAFF"})
    void kitchenAndStaffDenied(String role) {
        TestingAuthenticationToken token = authenticate(role);
        assertThrows(AccessDeniedException.class, controller::summary);
        assertThrows(AccessDeniedException.class, () -> controller.record(COUNT, token));
        assertThrows(AccessDeniedException.class, () -> controller.history("tea"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_ADMIN", "ROLE_SUPERADMIN"})
    void adminAndSuperAdminAllowed(String role) throws Exception {
        TestingAuthenticationToken token = authenticate(role);
        when(service.summary()).thenReturn(List.of(new InventoryRow("tea", "Tea", false, "NOT_COUNTED",
                null, null, null, 0, 0, 0, 0, null, null)));
        when(service.history("tea")).thenReturn(new InventoryHistory("tea", "Tea", false, List.of(), List.of()));
        InventoryEntry saved = new InventoryEntry();
        when(service.record(COUNT, "ravi")).thenReturn(saved);

        mvc.perform(get("/inventory"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].itemId").value("tea"))
                .andExpect(jsonPath("$[0].tracked").value(false));
        mvc.perform(get("/inventory/tea/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.itemId").value("tea"))
                .andExpect(jsonPath("$.counts").isArray());
        var response = controller.record(COUNT, token);
        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertSame(saved, response.getBody());
    }

    @Test
    void post_usesAuthenticatedName() throws Exception {
        TestingAuthenticationToken token = authenticate("ROLE_ADMIN");
        InventoryEntry saved = new InventoryEntry();
        saved.setId("entry-1");
        saved.setCreatedBy("ravi");
        when(service.record(COUNT, "ravi")).thenReturn(saved);

        mvc.perform(post("/inventory/entries").principal(token)
                        .contentType(MediaType.APPLICATION_JSON).content(COUNT_JSON))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value("entry-1"))
                .andExpect(jsonPath("$.createdBy").value("ravi"));
        verify(service).record(COUNT, "ravi");
    }

    @Test
    void postRejectsInvalidBodyBeforeCallingService() throws Exception {
        TestingAuthenticationToken token = authenticate("ROLE_ADMIN");
        mvc.perform(post("/inventory/entries").principal(token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"itemId":"tea","kind":"COUNT"}
                                """))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void serviceRejectionsReturnBadRequest() throws Exception {
        TestingAuthenticationToken token = authenticate("ROLE_ADMIN");
        when(service.record(COUNT, "ravi"))
                .thenThrow(new IllegalArgumentException("Inventory is only tracked for Beverages"));
        when(service.history("unknown"))
                .thenThrow(new IllegalArgumentException("No inventory history for this item"));

        mvc.perform(post("/inventory/entries").principal(token)
                        .contentType(MediaType.APPLICATION_JSON).content(COUNT_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Inventory is only tracked for Beverages"));
        mvc.perform(get("/inventory/unknown/history"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("No inventory history for this item"));
    }

    @Test
    void noUpdateOrDeleteMappings() {
        for (var method : InventoryController.class.getDeclaredMethods()) {
            assertFalse(method.isAnnotationPresent(PutMapping.class));
            assertFalse(method.isAnnotationPresent(PatchMapping.class));
            assertFalse(method.isAnnotationPresent(DeleteMapping.class));
        }
    }

    private static TestingAuthenticationToken authenticate(String role) {
        TestingAuthenticationToken token = new TestingAuthenticationToken("ravi", null, role);
        SecurityContextHolder.getContext().setAuthentication(token);
        return token;
    }
}
