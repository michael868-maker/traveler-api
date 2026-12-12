package com.traveler.traveler_api.shard;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;
import java.util.UUID;

/**
 * Chooses the shard for requests with an id in the path:
 * /api/travel-plans/{id}, /api/travel-plans/{id}/locations, /api/locations/{id}.
 * Plan and location ids end with the same character, so both give the plan's shard.
 */
@Component
public class ShardInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler){
        Object vars = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (vars instanceof Map<?, ?> map && map.get("id") instanceof String id) {
            try {
                ShardContext.set(ShardKey.of(UUID.fromString(id)));
            } catch (IllegalArgumentException ignored) {
                // not a UUID: the controller answers 400 "invalid id format"
            }
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex){
        ShardContext.clear();
    }
}
