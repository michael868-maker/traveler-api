/**
 * ============================================================================
 * CONFLICT FLOW: спільні плани та розв'язання конфліктів запису
 * ============================================================================
 * Кілька користувачів одночасно редагують ті самі "спільні" плани.
 * Кожне редагування виконується так, як це робив би клієнт з оптимістичним
 * блокуванням:
 *
 *   GET плану (отримуємо version) -> користувач думає -> PUT з цією version
 *     200 -> зміну збережено
 *     409 -> хтось встиг змінити запис раніше:
 *            GET (свіжа version) -> PUT ще раз (до MAX_ATTEMPTS спроб)
 *
 * Метрики:
 *   conflict_409            - скільки разів отримано 409
 *   conflict_resolved       - редагування, що завершились успіхом після 409
 *   conflict_unresolved     - редагування, що не вдалося зберегти за MAX_ATTEMPTS
 *   conflict_resolution     - частка розв'язаних конфліктів (1 = розв'язано)
 *   conflict_attempts       - кількість спроб PUT на одне редагування
 *   shared_updates_ok       - усі успішні PUT спільних записів
 *   shared_versions_total   - рахується в teardown: сума (version - 1) усіх
 *                             спільних записів. Має дорівнювати shared_updates_ok,
 *                             тобто жодне оновлення не загубилось.
 * ============================================================================
 */

import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';
import { ENDPOINTS, DEFAULT_HEADERS } from '../config/endpoints.js';

export const MAX_ATTEMPTS = 5;

const conflict409 = new Counter('conflict_409');
const conflictResolved = new Counter('conflict_resolved');
const conflictUnresolved = new Counter('conflict_unresolved');
const conflictResolution = new Rate('conflict_resolution');
const conflictAttempts = new Trend('conflict_attempts');
const sharedUpdatesOk = new Counter('shared_updates_ok');
const sharedVersionsTotal = new Counter('shared_versions_total');

// Thresholds for the conflict flow, added to options.thresholds of a test
export function conflictThresholds(minResolution = 0.99) {
    return {
        'conflict_409': ['count>0'],                        // conflicts really happen
        'conflict_resolution': [`rate>${minResolution}`],   // and are resolved by retry
    };
}

// 409 on PUT is an expected answer here, so it is not counted in http_req_failed
function params(op) {
    return {
        headers: DEFAULT_HEADERS,
        tags: { type: op === 'GET' ? 'read' : 'write', flow: 'conflict', endpoint: `conflict-${op}` },
        responseCallback: http.expectedStatuses(200, 409),
    };
}

function readPlan(planId) {
    const res = http.get(ENDPOINTS.TRAVEL_PLAN_BY_ID(planId), params('GET'));
    check(res, { 'shared plan read': (r) => r.status === 200 });
    return res.status === 200 ? JSON.parse(res.body) : null;
}

function putPlan(plan, label) {
    return http.put(
        ENDPOINTS.TRAVEL_PLAN_BY_ID(plan.id),
        JSON.stringify({ title: `Shared plan ${label}`, version: plan.version }),
        params('PUT'),
    );
}

function putLocation(location, label) {
    return http.put(
        ENDPOINTS.LOCATION_BY_ID(location.id),
        JSON.stringify({ notes: `Edited by ${label}`, version: location.version }),
        params('PUT'),
    );
}

/**
 * Creates shared plans with two locations each (call from setup()).
 * @returns {string[]} ids of the shared plans
 */
export function createSharedPlans(count) {
    const ids = [];
    for (let i = 1; i <= count; i++) {
        const res = http.post(ENDPOINTS.TRAVEL_PLANS, JSON.stringify({
            title: `Shared plan ${i}`,
            description: 'Plan edited by many users at once',
            currency: 'EUR',
            is_public: true,
        }), { headers: DEFAULT_HEADERS });
        if (res.status !== 201) {
            console.error(`Shared plan was not created: ${res.status} ${res.body}`);
            continue;
        }
        const planId = JSON.parse(res.body).id;
        for (let j = 1; j <= 2; j++) {
            http.post(ENDPOINTS.LOCATIONS_FOR_PLAN(planId), JSON.stringify({
                name: `Shared location ${i}.${j}`,
                notes: 'created',
            }), { headers: DEFAULT_HEADERS });
        }
        ids.push(planId);
    }
    console.log(`Created ${ids.length} shared plans for the conflict flow`);
    return ids;
}

/**
 * One edit of a shared record: GET -> think -> PUT, on 409: GET -> PUT again.
 * Half of the edits change the plan itself, the other half one of its locations.
 */
export function editSharedPlan(sharedIds, thinkMin, thinkMax) {
    if (!sharedIds || sharedIds.length === 0) return;

    const planId = sharedIds[Math.floor(Math.random() * sharedIds.length)];
    const editLocation = Math.random() < 0.5;
    const locIndex = Math.floor(Math.random() * 2);
    const label = `vu${__VU}-it${__ITER}`;

    let plan = readPlan(planId);
    if (!plan) return;

    // user is filling the form, meanwhile others can save their changes
    sleep(Math.random() * (thinkMax - thinkMin) + thinkMin);

    let attempts = 0;
    let hadConflict = false;

    while (attempts < MAX_ATTEMPTS) {
        attempts++;

        let res;
        if (editLocation) {
            const location = plan.locations && plan.locations[locIndex];
            if (!location) return;
            res = putLocation(location, label);
        } else {
            res = putPlan(plan, label);
        }

        if (res.status === 200) {
            sharedUpdatesOk.add(1);
            conflictAttempts.add(attempts);
            if (hadConflict) {
                conflictResolved.add(1);
                conflictResolution.add(1);
            }
            check(res, { 'shared edit saved': () => true });
            return;
        }

        if (res.status !== 409) {
            check(res, { 'shared edit saved': () => false });
            console.error(`Shared edit failed with ${res.status}: ${res.body}`);
            return;
        }

        // 409: somebody saved first. Read the fresh version and try again
        conflict409.add(1);
        hadConflict = true;
        sleep(Math.random() * 0.1 * attempts); // short random backoff

        plan = readPlan(planId);
        if (!plan) return;
    }

    // could not save after MAX_ATTEMPTS
    conflictAttempts.add(attempts);
    conflictUnresolved.add(1);
    conflictResolution.add(0);
}

/**
 * Checks that no update was lost and deletes the shared plans (call from teardown()).
 * Every successful PUT increments version by 1, so the sum of (version - 1)
 * over all shared plans and locations must equal shared_updates_ok.
 */
export function verifyAndDeleteSharedPlans(sharedIds) {
    if (!sharedIds) return;
    let total = 0;
    for (const planId of sharedIds) {
        const res = http.get(ENDPOINTS.TRAVEL_PLAN_BY_ID(planId), { headers: DEFAULT_HEADERS });
        if (res.status !== 200) continue;
        const plan = JSON.parse(res.body);
        total += plan.version - 1;
        for (const location of plan.locations || []) {
            total += location.version - 1;
        }
        http.del(ENDPOINTS.TRAVEL_PLAN_BY_ID(planId), null, { headers: DEFAULT_HEADERS });
    }
    sharedVersionsTotal.add(total);
    console.log(`Sum of (version - 1) of shared records: ${total} (must be equal to shared_updates_ok)`);
}
