// SPDX-License-Identifier: Apache-2.0
package net.protectsatellite;

import java.time.OffsetDateTime;
import java.util.*;
import me.jxl.kiosk.plugins.PluginHost;

/** Fake KS entity feed only. Event entity states are the time of the entity's last event. */
final class RingWatchTest {
    static class Host implements PluginHost {
        final List<String> subscriptions = new ArrayList<>(), removed = new ArrayList<>();
        public void showWindow(String t, String m, String b) {} public void hideWindow() {} public void log(String s) { throw new AssertionError("RingWatch logs only through PluginLog"); }
        public void subscribe(String event) { if (subscriptions.size() == 16) throw new IllegalArgumentException("At most 16 entity subscriptions per plugin"); subscriptions.add(event); }
        public void unsubscribe(String event) { subscriptions.remove(event); removed.add(event); }
    }
    static final long NOW = OffsetDateTime.parse("2026-12-01T10:00:00+00:00").toInstant().toEpochMilli();
    static Map<String, Object> snapshot(String status, String state, String type) {
        Map<String, Object> attributes = new HashMap<>(); attributes.put("friendly_name", "Gate\nDoorbell");
        if (type != null) attributes.put("event_type", type);
        Map<String, Object> snapshot = new HashMap<>(); snapshot.put("status", status); snapshot.put("state", state); snapshot.put("attributes", attributes);
        return snapshot;
    }
    static Map<String, Object> ring(String state) { return snapshot("available", state, "ring"); }
    static void run() throws Exception {
        long earlier = RingWatch.time("2026-12-01T09:00:00.123+00:00");
        CoreTest.check(earlier == NOW - 3_600_000 + 123 && RingWatch.time("2026-12-01T09:00:00Z") == NOW - 3_600_000, "HA event timestamps parse with and without fractions");
        CoreTest.check(RingWatch.time("unknown") < 0 && RingWatch.time(null) < 0 && RingWatch.time(42) < 0, "Non-timestamp states are not events");
        CoreTest.check(!RingWatch.decide(null, ring("2026-12-01T09:59:59+00:00")).ring(), "The first state after subscribing is never a ring");
        CoreTest.check(RingWatch.decide(earlier, ring("2026-12-01T09:59:59+00:00")).ring(), "A newer recent ring opens the doorbell");
        CoreTest.check(RingWatch.decide(earlier, snapshot("available", "2026-12-01T09:59:59+00:00", null)).ring(), "Entities without event_type still ring");
        CoreTest.check(!RingWatch.decide(earlier, ring("2026-12-01T09:00:00.123+00:00")).ring(), "An unchanged or restored timestamp is not a ring");
        CoreTest.check(!RingWatch.decide(earlier, ring("2026-12-01T08:00:00+00:00")).ring(), "An older timestamp is not a ring");
        CoreTest.check(!RingWatch.decide(earlier, snapshot("available", "2026-12-01T09:59:59+00:00", "motion")).ring(), "Other event types are not rings");
        CoreTest.check(RingWatch.decide(earlier, ring("2026-12-01T09:30:00+00:00")).ring(), "No comparison with the kiosk clock: a newer event always rings");
        CoreTest.check(RingWatch.decide(null, snapshot("unknown", "unknown", null)).reference == 0 && RingWatch.decide(0L, ring("2026-12-01T09:59:59+00:00")).ring(), "A never-used entity's first ring opens the doorbell");
        CoreTest.check(RingWatch.decide(RingWatch.Decision.RECONNECTED, snapshot("unknown", "unknown", null)).reference == RingWatch.Decision.KEEP
            && !RingWatch.decide(RingWatch.Decision.RECONNECTED, ring("2026-12-01T09:59:59+00:00")).ring(), "After a reconnect the next event is the reference, never a ring");
        CoreTest.check(RingWatch.decide(null, snapshot("unavailable", "unavailable", null)).reference == RingWatch.Decision.KEEP, "An unavailable entity sets no reference");
        for (String status : new String[] {"unknown", "unavailable", "connecting", "disconnected", "missing", "too_large", "not_configured"})
            CoreTest.check(!RingWatch.decide(earlier, snapshot(status, null, null)).ring(), "Not a ring while " + status);
        for (String state : new String[] {"unknown", "unavailable", ""})
            CoreTest.check(!RingWatch.decide(earlier, snapshot("available", state, null)).ring(), "Not a ring in state " + state);
        CoreTest.check(RingWatch.respond(false, true, true, true) == RingWatch.Response.OPEN, "A command always replaces the viewer");
        CoreTest.check(RingWatch.respond(true, false, false, false) == RingWatch.Response.OPEN, "A ring opens its doorbell");
        CoreTest.check(RingWatch.respond(true, false, false, true) == RingWatch.Response.KEEP_TALK, "A ring never replaces live Talk");
        CoreTest.check(RingWatch.respond(true, false, true, false) == RingWatch.Response.RINGING_AGAIN && RingWatch.respond(true, false, true, true) == RingWatch.Response.RINGING_AGAIN, "A second ring keeps the doorbell's viewer");
        CoreTest.check(RingWatch.respond(true, false, false, false) == RingWatch.Response.OPEN, "A ring for a doorbell whose stream failed (not playing) reconnects it");
        CoreTest.check(RingWatch.respond(true, true, false, false) == RingWatch.Response.KEEP_SETUP, "A ring never closes a Setup in use");
        CoreTest.check(RingWatch.wakes(RingWatch.Response.OPEN, true, true) && RingWatch.wakes(RingWatch.Response.RINGING_AGAIN, true, true), "A ring wakes the screen when it opens a doorbell or rings again");
        CoreTest.check(!RingWatch.wakes(RingWatch.Response.OPEN, false, true) && !RingWatch.wakes(RingWatch.Response.RINGING_AGAIN, true, false), "Commands never wake the screen, nor rings with waking turned off");
        CoreTest.check(!RingWatch.wakes(RingWatch.Response.KEEP_TALK, true, true) && !RingWatch.wakes(RingWatch.Response.KEEP_SETUP, true, true), "Talk or Setup in use: someone is at the tablet, no wake");
        CoreTest.check(RingWatch.setupInUse(true, true, false) && RingWatch.setupInUse(true, false, true), "Setup opened or touched by the user keeps rings out");
        CoreTest.check(!RingWatch.setupInUse(true, false, false) && !RingWatch.setupInUse(false, true, true), "An untouched Setup opened by a connection failure lets a ring through");
        CoreTest.check(RingWatch.respond(true, RingWatch.setupInUse(true, false, false), false, false) == RingWatch.Response.OPEN, "A ring replaces an untouched failure Setup");

        Host host = new Host(); RingWatch watch = new RingWatch(host);
        watch.select(Arrays.asList("", "lock.front", "event.gate", "event.gate", "event.front/../x", "event.front"));
        CoreTest.check(host.subscriptions.equals(Arrays.asList("ha.entity.event.gate", "ha.entity.event.front")), "Only valid, distinct event entities are watched");
        String gate = "ks.ha.entity.event.gate";
        CoreTest.check(watch.event(gate, snapshot("connecting", null, null)) == null && watch.event(gate, ring("2026-12-01T09:00:00+00:00")) == null, "Subscribing reports the current state without ringing");
        RingWatch.Ring rang = watch.event(gate, ring("2026-12-01T09:59:58+00:00"));
        CoreTest.check(rang != null && rang.entity.equals("event.gate") && rang.name.equals("Gate Doorbell"), "A new ring names its entity and sanitized friendly name");
        CoreTest.check(watch.event(gate, ring("2026-12-01T09:59:58+00:00")) == null, "An attribute-only update of the same event does not ring again");
        CoreTest.check(watch.event(gate, snapshot("disconnected", null, null)) == null && watch.event(gate, snapshot("unknown", "unknown", null)) == null
            && watch.event(gate, ring("2026-12-01T09:59:58+00:00")) == null, "A reconnect or HA restart restoring the last event does not ring");
        CoreTest.check(watch.event(gate, snapshot("connecting", null, null)) == null && watch.event(gate, ring("2026-12-01T09:59:58.500+00:00")) == null, "A ring missed while KS was disconnected never opens late");
        String fresh = "ks.ha.entity.event.front";
        CoreTest.check(watch.event(fresh, snapshot("unknown", "unknown", null)) == null && watch.event(fresh, ring("2026-12-01T09:59:57+00:00")) != null, "The first ring of a never-used doorbell entity opens it");
        CoreTest.check(watch.event(gate, ring("2026-12-01T09:59:59+00:00")) != null, "The next press after a restore rings");
        CoreTest.check(watch.event("ks.ha.entity.event.other", ring("2026-12-01T09:59:59+00:00")) == null && watch.event("ks.ha.entity.lock.front", ring("2026-12-01T09:59:59+00:00")) == null, "Unwatched entities never ring");

        watch.select(Collections.singletonList("event.front"));
        CoreTest.check(host.subscriptions.equals(Collections.singletonList("ha.entity.event.front")) && host.removed.contains("ha.entity.event.gate"), "Changed settings unsubscribe removed entities");
        CoreTest.check(watch.event(gate, ring("2026-12-01T09:59:59.500+00:00")) == null, "Late events of a removed entity are ignored");
        watch.select(Arrays.asList("event.front", "event.gate"));
        CoreTest.check(watch.event(gate, ring("2026-12-01T09:59:59.600+00:00")) == null, "A re-added entity starts again from its current state");
        List<String> many = new ArrayList<>(); for (int i = 0; i < 20; i++) many.add("event.bell_" + i);
        Host full = new Host(); new RingWatch(full).select(many);
        CoreTest.check(full.subscriptions.size() == RingWatch.MAX_ENTITIES, "At most 15 ring entities, keeping one subscription for the door lock");
        Host refusing = new Host() { public void subscribe(String event) { throw new IllegalStateException("SDK 1 host.read access is required"); } };
        RingWatch unavailable = new RingWatch(refusing); unavailable.select(Collections.singletonList("event.gate"));
        CoreTest.check(unavailable.event(gate, ring("2026-12-01T09:59:59+00:00")) == null, "A refused subscription is not watched");
        watch.stop(); int removedBefore = host.removed.size();
        watch.select(Collections.emptyList());
        CoreTest.check(watch.event(gate, ring("2026-12-01T09:59:59.900+00:00")) == null && host.removed.size() == removedBefore, "A stopped plugin never calls the host or rings");

        Map<String, Object> values = DoorbellsTest.config(); values.put("ringEntity", "event.front");
        Map<String, Object> gateRow = new HashMap<>(DoorbellsTest.row("Gate", "cam2", "high", "lock.gate")); gateRow.put("ringEntity", "event.gate");
        values.put(Doorbells.LIST, Arrays.asList(gateRow, DoorbellsTest.row("Garden", "cam4", "low", "")));
        CoreTest.check(Doorbells.ringEntities(values).equals(Arrays.asList("event.front", "event.gate")), "The default ring entity comes first, then the rows'");
        CoreTest.check(Doorbells.ringing(values, "event.front").primary() && Doorbells.ringing(values, "event.gate").label.equals("Gate") && Doorbells.ringing(values, "event.old") == null, "A ring opens the doorbell that uses its entity");
        CoreTest.check(Doorbells.ringEntities(RemoteSetupTest.config()).isEmpty(), "Without ring entities nothing is watched");
    }
}
