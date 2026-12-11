package com.hostel.ordering.repository;

import com.hostel.ordering.model.KitchenHours;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface KitchenHoursRepository extends MongoRepository<KitchenHours, String> {}
