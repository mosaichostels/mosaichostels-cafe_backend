package com.hostel.ordering.housekeeping;

public class WashroomSelfCheckException extends RuntimeException {
    public WashroomSelfCheckException() {
        super("You cannot check a washroom you cleaned");
    }
}
