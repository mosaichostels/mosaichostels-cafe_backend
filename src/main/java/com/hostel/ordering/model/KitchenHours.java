package com.hostel.ordering.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "kitchen_hours")
public record KitchenHours(@Id String id, boolean enabled, String open, String close) {}
