package com.traveler.traveler_api.dto;


import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record LocationResponse(
        UUID id,
        UUID travelPlanId,
        String name,
        String address,
        BigDecimal latitude,
        BigDecimal longitude,
        Integer visitOrder,
        OffsetDateTime arrivalDate,
        OffsetDateTime departureDate,
        BigDecimal budget,
        String notes,
        Integer version,
        OffsetDateTime createdAt
) {
}
