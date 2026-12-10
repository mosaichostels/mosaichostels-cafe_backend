package com.hostel.ordering.housekeeping;

public class WashroomStateException extends RuntimeException {
    private final WashroomItem current;

    public WashroomStateException(WashroomItem current) {
        super("Washroom item changed or cannot be updated in its current state");
        this.current = current;
    }

    public WashroomItem getCurrent() {
        return current;
    }
}
