package com.hostel.ordering.controller;

import com.hostel.ordering.exception.GlobalExceptionHandler;
import com.hostel.ordering.housekeeping.WashroomItem;
import com.hostel.ordering.housekeeping.WashroomItemRepository;
import com.hostel.ordering.housekeeping.WashroomService;
import com.hostel.ordering.service.AuditService;
import com.hostel.ordering.service.CleaningNotifier;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static com.hostel.ordering.housekeeping.WashroomStatus.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WashroomControllerTest {

    private final WashroomItemRepository items = mock(WashroomItemRepository.class);
    private final MongoTemplate mongo = mock(MongoTemplate.class);
    private final CleaningNotifier notifier = mock(CleaningNotifier.class);
    private final AuditService audit = mock(AuditService.class);
    private final WashroomService service = new WashroomService(items, mongo);
    private final WashroomController controller = new WashroomController(service, notifier, audit);
    private MockMvc mvc;
    private WashroomItem item;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
        item = new WashroomItem();
        item.setId("w1");
        item.setDormName("Dorm 2");
        item.setStatus(OPEN);
        when(items.findById("w1")).thenReturn(Optional.of(item));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void housekeepingMarksDone(boolean sendEmptyJson) throws Exception {
        WashroomItem done = doneItem();
        when(mongo.findAndModify(any(), any(), any(), eq(WashroomItem.class))).thenReturn(done);
        var request = post("/washrooms/w1/done").principal(new TestingAuthenticationToken("hk1", null));
        if (sendEmptyJson) {
            request.contentType(APPLICATION_JSON).content("{}");
        }

        mvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("w1"))
                .andExpect(jsonPath("$.dormName").value("Dorm 2"))
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.doneBy").value("hk1"));

        verify(notifier).washroomDone("w1", "Dorm 2", "hk1");
    }

    @Test
    void selfVerify403() throws Exception {
        when(items.findById("w1")).thenReturn(Optional.of(doneItem()));

        mvc.perform(post("/washrooms/w1/verify")
                        .principal(new TestingAuthenticationToken("hk1", null, "ROLE_ADMIN", "ROLE_HOUSEKEEPING")))
                .andExpect(status().isForbidden())
                .andExpect(content().json("{\"error\":\"You cannot check a washroom you cleaned\"}", true));
        verifyNoInteractions(audit, notifier);
    }

    @Test
    void secondVerify409WithCurrentItem() throws Exception {
        item.setStatus(VERIFIED);
        item.setVerifiedBy("admin1");
        when(mongo.findAndModify(any(), any(), any(), eq(WashroomItem.class))).thenReturn(item, null);

        mvc.perform(post("/washrooms/w1/verify").principal(new TestingAuthenticationToken("admin1", null)))
                .andExpect(status().isOk());
        mvc.perform(post("/washrooms/w1/verify").principal(new TestingAuthenticationToken("admin2", null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").isNotEmpty())
                .andExpect(jsonPath("$.item.status").value("VERIFIED"))
                .andExpect(jsonPath("$.item.verifiedBy").value("admin1"));
        verify(audit).logAction(eq("WASHROOM_VERIFIED"), contains("w1"));
    }

    @Test
    void rejectBlankReason400() throws Exception {
        mvc.perform(reject("   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());
        verifyNoInteractions(mongo, audit, notifier);
    }

    @Test
    void rejectReason201Chars400() throws Exception {
        mvc.perform(reject("x".repeat(201)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());
        verifyNoInteractions(mongo, audit, notifier);
    }

    @Test
    void rejectAuditsAndPushesTrimmedReasonEvenWhenAuditFails() throws Exception {
        WashroomItem rejected = doneItem();
        rejected.setStatus(OPEN);
        rejected.setRejectReason("Please mop the floor");
        when(mongo.findAndModify(any(), any(), any(), eq(WashroomItem.class))).thenReturn(rejected);
        doThrow(new IllegalStateException("audit down")).when(audit).logAction(anyString(), anyString());

        mvc.perform(reject(" Please mop the floor "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rejectReason").value("Please mop the floor"));
        verify(audit).logAction(eq("WASHROOM_REJECTED"), contains("w1"));
        verify(notifier).washroomRejected("w1", "Dorm 2", "Please mop the floor");
    }

    @Test
    void verifyStillSucceedsWhenAuditFails() throws Exception {
        item.setStatus(VERIFIED);
        when(mongo.findAndModify(any(), any(), any(), eq(WashroomItem.class))).thenReturn(item);
        doThrow(new IllegalStateException("audit down")).when(audit).logAction(anyString(), anyString());

        mvc.perform(post("/washrooms/w1/verify").principal(new TestingAuthenticationToken("admin1", null)))
                .andExpect(status().isOk());
        verify(audit).logAction(eq("WASHROOM_VERIFIED"), contains("w1"));
    }

    @Test
    void removeStillSucceedsWhenAuditFails() throws Exception {
        when(mongo.findAndRemove(any(), eq(WashroomItem.class))).thenReturn(item);
        doThrow(new IllegalStateException("audit down")).when(audit).logAction(anyString(), anyString());

        mvc.perform(delete("/washrooms/w1").principal(new TestingAuthenticationToken("admin1", null)))
                .andExpect(status().isNoContent());
        verify(audit).logAction(eq("WASHROOM_REMOVED"), contains("w1"));
    }

    @Test
    void listSeparatesOpenAndAwaitingCheck() throws Exception {
        when(items.findByStatusOrderByCreatedAtAsc(OPEN)).thenReturn(List.of(item));
        when(items.findByStatusOrderByCreatedAtAsc(DONE)).thenReturn(List.of(doneItem()));

        mvc.perform(get("/washrooms"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.open[0].status").value("OPEN"))
                .andExpect(jsonPath("$.awaitingCheck[0].status").value("DONE"));
    }

    @Test
    void unknownIdReturns404() throws Exception {
        mvc.perform(post("/washrooms/missing/verify").principal(new TestingAuthenticationToken("admin", null)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").isNotEmpty());
        verifyNoInteractions(audit, notifier);
    }

    private static WashroomItem doneItem() {
        WashroomItem done = new WashroomItem();
        done.setId("w1");
        done.setDormName("Dorm 2");
        done.setStatus(DONE);
        done.setDoneBy("hk1");
        return done;
    }

    private static MockHttpServletRequestBuilder reject(String reason) {
        return post("/washrooms/w1/reject").contentType(APPLICATION_JSON)
                .content("{\"reason\":\"" + reason + "\"}").principal(new TestingAuthenticationToken("admin1", null));
    }
}
