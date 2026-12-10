package com.hostel.ordering.dto;

import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CreateOrderRequestValidationTest {

    @Test
    void overlongBookingNameIsRejected() {
        CreateOrderRequest req = new CreateOrderRequest();
        req.setBookingName("x".repeat(101));
        req.setDormitory("Dorm");
        req.setItems(new ArrayList<>(List.of(new com.hostel.ordering.model.OrderItem())));

        var violations = Validation.buildDefaultValidatorFactory().getValidator().validate(req);

        assertFalse(violations.isEmpty());
    }

    @Test
    void kitchenInstructionsOver300IsRejected() {
        CreateOrderRequest req = validRequest();
        req.setKitchenInstructions("a".repeat(301));

        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var violations = factory.getValidator().validate(req);

            assertEquals(1, violations.size());
            assertEquals("kitchenInstructions", violations.iterator().next().getPropertyPath().toString());
        }
    }

    @Test
    void kitchenInstructionsAt300IsAccepted() {
        CreateOrderRequest req = validRequest();
        req.setKitchenInstructions("a".repeat(300));

        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertTrue(factory.getValidator().validate(req).isEmpty());
        }
    }

    @Test
    void missingKitchenInstructionsIsAccepted() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertTrue(factory.getValidator().validate(validRequest()).isEmpty());
        }
    }

    private CreateOrderRequest validRequest() {
        CreateOrderRequest req = new CreateOrderRequest();
        req.setBookingName("Joy");
        req.setDormitory("Dorm");
        req.setItems(List.of(new com.hostel.ordering.model.OrderItem()));
        return req;
    }
}
