package com.traveler.traveler_api.service;

import com.traveler.traveler_api.cache.TravelPlanCache;
import com.traveler.traveler_api.dto.LocationCreateRequest;
import com.traveler.traveler_api.dto.LocationResponse;
import com.traveler.traveler_api.dto.LocationUpdateRequest;
import com.traveler.traveler_api.exception.BadRequestException;
import com.traveler.traveler_api.exception.ConflictException;
import com.traveler.traveler_api.exception.NotFoundException;
import com.traveler.traveler_api.repository.LocationJsonRepository;
import com.traveler.traveler_api.repository.TravelPlanRepository;
import com.traveler.traveler_api.shard.ShardKey;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Lab 8: locations live in the JSONB array travel_plans.locations.
 * Every change first locks the plan row (SELECT ... FOR UPDATE), so changes of
 * one plan document are serialized: this keeps visit_order unique and the
 * optimistic locking (version of each location) correct.
 */
@Service
public class LocationService {
    private final LocationJsonRepository locationRepository;
    private final TravelPlanRepository planRepository;
    private final TravelPlanCache planCache;

    public LocationService(LocationJsonRepository locationRepository, TravelPlanRepository planRepository,
                           TravelPlanCache planCache){
        this.locationRepository = locationRepository;
        this.planRepository = planRepository;
        this.planCache = planCache;
    }

    @Transactional
    public LocationResponse create(UUID planId, LocationCreateRequest req){
        checkTimes(req.arrivalDate(), req.departureDate());

        lockPlanOrThrow(planId);

        int nextOrder = locationRepository.maxVisitOrder(planId) + 1;
        // same last character as the plan id: the location stays in the plan's shard
        UUID id = ShardKey.newIdInShardOf(planId);

        locationRepository.add(planId, id, req.name().trim(), req.address(), req.latitude(), req.longitude(),
                nextOrder, req.arrivalDate(), req.departureDate(), req.budget(), req.notes());

        planCache.evictAfterCommit(planId);

        return getLocationOrThrow(id);
    }

    @Transactional
    public LocationResponse update(UUID id, LocationUpdateRequest req){
        UUID planId = getLocationOrThrow(id).travelPlanId();
        lockPlanOrThrow(planId);
        LocationResponse current = getLocationOrThrow(id);   // re-read under the lock

        String name = current.name();
        if (req.name() != null) {
            name = req.name().trim();
        }
        String address = valueOrDefault(req.address(), current.address());
        BigDecimal latitude = valueOrDefault(req.latitude(), current.latitude());
        BigDecimal longitude = valueOrDefault(req.longitude(), current.longitude());
        Integer visitOrder = valueOrDefault(req.visitOrder(), current.visitOrder());
        OffsetDateTime arrival = valueOrDefault(req.arrivalDate(), current.arrivalDate());
        OffsetDateTime departure = valueOrDefault(req.departureDate(), current.departureDate());
        BigDecimal budget = valueOrDefault(req.budget(), current.budget());
        String notes = valueOrDefault(req.notes(), current.notes());

        checkTimes(arrival, departure);

        int updatedRows = locationRepository.updateWithVersion(planId, id, name, address, latitude,
                longitude, visitOrder, arrival, departure, budget, notes, req.version());

        if (updatedRows == 0) {
            throw new ConflictException("Conflict: location was modified by another user", current.version());
        }
        // the old UNIQUE (travel_plan_id, visit_order) constraint, now checked under the plan lock
        if (visitOrder != null && locationRepository.orderTaken(planId, visitOrder, id)) {
            throw new ConflictException("Conflict: visit_order " + visitOrder + " is already used in this plan", null);
        }

        planCache.evictAfterCommit(planId);

        return getLocationOrThrow(id);
    }

    @Transactional
    public void delete(UUID id){
        UUID planId = getLocationOrThrow(id).travelPlanId();
        lockPlanOrThrow(planId);
        locationRepository.delete(planId, id);
        planCache.evictAfterCommit(planId);
    }

    private void lockPlanOrThrow(UUID planId){
        if (planRepository.findByIdForUpdate(planId).isEmpty()) {
            throw new NotFoundException("Travel plan not found");
        }
    }

    private LocationResponse getLocationOrThrow(UUID id){
        Optional<LocationResponse> location = locationRepository.findById(id);
        if (location.isEmpty()) {
            throw new NotFoundException("Location not found");
        }
        return location.get();
    }

    private void checkTimes(OffsetDateTime arrival, OffsetDateTime departure){
        if (arrival != null && departure != null && departure.isBefore(arrival)) {
            throw new BadRequestException("Validation error: departure_date must be on or after arrival_date");
        }
    }

    private static <T> T valueOrDefault(T value, T fallback){
        if (value != null) {
            return value;
        }
        return fallback;
    }
}
