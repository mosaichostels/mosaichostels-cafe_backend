package com.hostel.ordering.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.hostel.ordering.model.User;
import com.hostel.ordering.repository.UserRepository;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CleaningNotifierTest {

    UserRepository users;
    FCMNotificationService fcm;
    CleaningNotifier notifier;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        fcm = mock(FCMNotificationService.class);
        notifier = new CleaningNotifier(users, fcm, java.time.Clock.fixed(java.time.Instant.parse("2026-11-13T05:00:00Z"), com.hostel.ordering.pms.PmsDates.IST));
    }

    private static User user(String id, String token, String... roles) {
        User u = new User();
        u.setId(id);
        u.setUsername(id);
        u.setFcmToken(token);
        u.setRoles(Set.of(roles));
        return u;
    }

    @Test
    void listSubmittedPushesHousekeepingWithTokenOnly() {
        when(users.findByRolesContaining("ROLE_HOUSEKEEPING")).thenReturn(
                List.of(user("a", "tokA", "ROLE_HOUSEKEEPING"), user("b", "", "ROLE_HOUSEKEEPING"),
                        user("c", null, "ROLE_HOUSEKEEPING")));
        notifier.listSubmitted(3);
        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(fcm, times(1)).sendNotificationToToken(eq("tokA"), eq("Cleaning list"), eq("3 bed(s) to clean"), data.capture());
        assertEquals(Map.of("type", "CLEANING_LIST"), data.getValue());
    }

    private void todayBody(int added, int tasks, String expected) {
        when(users.findByRolesContaining("ROLE_HOUSEKEEPING")).thenReturn(List.of(user("a", "tokA", "ROLE_HOUSEKEEPING")));
        notifier.todaySubmitted(added, tasks);
        verify(fcm).sendNotificationToToken(eq("tokA"), eq("Cleaning list"), eq(expected), eq(Map.of("type", "CLEANING_LIST")));
    }

    @Test
    void todayWordingBedsAndTasks() { todayBody(3, 12, "Today's cleaning: 3 bed(s), 12 task(s)"); }

    @Test
    void todayWordingBedsOnly() { todayBody(3, 0, "Today's cleaning: 3 bed(s)"); }

    @Test
    void todayWordingTasksOnly() { todayBody(0, 12, "Today's cleaning: 12 task(s)"); }

    @Test
    void todayWordingNeither() { todayBody(0, 0, "Today's cleaning is ready"); }

    @Test
    void listSubmittedZeroSendsNothing() {
        notifier.listSubmitted(0);
        verifyNoInteractions(fcm, users);
    }

    @Test
    void cleanedNotifiesAdminAndSuperadminOnceEach() {
        User both = user("x", "tokX", "ROLE_ADMIN", "ROLE_SUPERADMIN");
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(both, user("y", "", "ROLE_ADMIN")));
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(List.of(both, user("z", "tokZ", "ROLE_SUPERADMIN")));
        notifier.cleaned("Dorm 1 Bed 2", "hk1", "CONFIRMED");
        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(fcm, times(1)).sendNotificationToToken(eq("tokX"), eq("Bed cleaned"),
                eq("Dorm 1 Bed 2 cleaned by hk1. eZee updated."), data.capture());
        verify(fcm, times(1)).sendNotificationToToken(eq("tokZ"), any(), any(), any());
        verifyNoMoreInteractions(fcm);
        assertEquals(Map.of("type", "CLEANING_DONE"), data.getValue());
    }

    @Test
    void cleanedBodyForOtherOutcomes() {
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(user("x", "t", "ROLE_ADMIN")));
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(List.of());
        for (String o : List.of("NOT_CONFIRMED", "OFF", "FAILED")) {
            notifier.cleaned("R", "u", o);
        }
        verify(fcm, times(3)).sendNotificationToToken(eq("t"), eq("Bed cleaned"),
                eq("R cleaned by u. eZee not updated: set it Clean in eZee."), any());
    }

    @Test
    void throwingFcmDoesNotPropagateAndOthersStillSent() {
        when(users.findByRolesContaining("ROLE_HOUSEKEEPING")).thenReturn(
                List.of(user("a", "t1", "ROLE_HOUSEKEEPING"), user("b", "t2", "ROLE_HOUSEKEEPING")));
        doThrow(new RuntimeException("down")).when(fcm).sendNotificationToToken(eq("t1"), any(), any(), any());
        assertDoesNotThrow(() -> notifier.listSubmitted(1));
        verify(fcm).sendNotificationToToken(eq("t2"), any(), any(), any());
    }

    @Test
    void throwingRepositoryDoesNotPropagate() {
        when(users.findByRolesContaining(anyString())).thenThrow(new RuntimeException("db"));
        assertDoesNotThrow(() -> notifier.cleaned("R", "u", "OFF"));
        assertDoesNotThrow(() -> notifier.listSubmitted(2));
    }

    @Test
    void scheduleNotSubmittedGoesToAdminAndSuperadminOnly() {
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(user("x", "tokX", "ROLE_ADMIN")));
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(List.of(user("z", "tokZ", "ROLE_SUPERADMIN")));
        notifier.scheduleNotSubmitted();
        Map<String, String> data = Map.of("type", "SCHEDULE_REMINDER");
        verify(fcm).sendNotificationToToken("tokX", "Cleaning schedule", "Today's schedule has not been submitted.", data);
        verify(fcm).sendNotificationToToken("tokZ", "Cleaning schedule", "Today's schedule has not been submitted.", data);
        verify(users, never()).findByRolesContaining("ROLE_HOUSEKEEPING");
        verifyNoMoreInteractions(fcm);
    }

    @Test
    void taskDoneNotifiesAdminAndSuperadminOnceEachWithoutDateWhenToday() {
        User both = user("x", "tokX", "ROLE_ADMIN", "ROLE_SUPERADMIN");
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(both, user("y", "", "ROLE_ADMIN")));
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(List.of(both, user("z", "tokZ", "ROLE_SUPERADMIN")));
        notifier.taskDone("Clean washroom", "hk1", "2026-11-13");
        Map<String, String> data = Map.of("type", "CLEANING_DONE");
        verify(fcm, times(1)).sendNotificationToToken("tokX", "Task done", "Clean washroom done by hk1", data);
        verify(fcm, times(1)).sendNotificationToToken("tokZ", "Task done", "Clean washroom done by hk1", data);
        verifyNoMoreInteractions(fcm);
        verify(users, never()).findByRolesContaining("ROLE_HOUSEKEEPING");
    }

    @Test
    void taskDoneAppendsDateWhenNotToday() {
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(user("x", "tokX", "ROLE_ADMIN")));
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(List.of());
        notifier.taskDone("Mop floor", "hk1", "2026-11-12");
        verify(fcm).sendNotificationToToken("tokX", "Task done", "Mop floor done by hk1 (2026-11-12)", Map.of("type", "CLEANING_DONE"));
    }

    @Test
    void donePushesAdmins() {
        User both = user("admin", "admin-token", "ROLE_ADMIN", "ROLE_SUPERADMIN");
        when(users.findByRolesContaining("ROLE_ADMIN")).thenReturn(List.of(both));
        when(users.findByRolesContaining("ROLE_SUPERADMIN")).thenReturn(
                List.of(both, user("superadmin", "super-token", "ROLE_SUPERADMIN")));
        notifier.washroomDone("w1", "Dorm 2", "hk1");

        Map<String, String> data = Map.of("type", "WASHROOM_DONE", "itemId", "w1");
        verify(fcm).sendNotificationToToken("admin-token", "Washroom done", "Dorm 2 washroom done by hk1", data);
        verify(fcm).sendNotificationToToken("super-token", "Washroom done", "Dorm 2 washroom done by hk1", data);
        verify(users).findByRolesContaining("ROLE_ADMIN");
        verify(users).findByRolesContaining("ROLE_SUPERADMIN");
        verifyNoMoreInteractions(fcm, users);
    }

    @Test
    void rejectPushesHousekeeping() {
        when(users.findByRolesContaining("ROLE_HOUSEKEEPING"))
                .thenReturn(List.of(user("hk1", "hk-token", "ROLE_HOUSEKEEPING")));
        notifier.washroomRejected("w1", "Dorm 2", "Mop the floor");

        verify(fcm).sendNotificationToToken("hk-token", "Washroom needs another clean", "Dorm 2: Mop the floor",
                Map.of("type", "WASHROOM_REJECTED", "itemId", "w1"));
        verify(users).findByRolesContaining("ROLE_HOUSEKEEPING");
        verifyNoMoreInteractions(fcm, users);
    }

    @Test
    void taskDoneFailureDoesNotPropagate() {
        when(users.findByRolesContaining(anyString())).thenThrow(new RuntimeException("db"));
        assertDoesNotThrow(() -> notifier.taskDone("t", "u", "2026-11-13"));
    }
}
