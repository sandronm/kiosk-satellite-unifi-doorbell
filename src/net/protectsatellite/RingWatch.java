// SPDX-License-Identifier: Apache-2.0
package net.protectsatellite;

import java.time.OffsetDateTime;
import java.util.*;
import me.jxl.kiosk.plugins.PluginHost;

/** Optional ring detection from Home Assistant event entities, through KS's read-only entity feed.
 * An event entity's state is the time of its last event, so only a time newer than the reference is a ring.
 * The first state after subscribing or after KS reconnects to HA becomes the reference, never a ring, so a
 * restored or missed event never opens the viewer. An entity never used before ("unknown" when first
 * subscribed) makes its first event a ring; after a reconnect "unknown" is only a passing state.
 * UniFi Protect doorbell entities report event_type; when present, only "ring" counts.
 */
final class RingWatch {
    static final class Ring {
        final String entity, name;
        Ring(String entity, String name) { this.entity = entity; this.name = name; }
    }
    /** What a show request does to the open viewer. */
    enum Response { OPEN, KEEP_SETUP, RINGING_AGAIN, KEEP_TALK }
    static final class Decision {
        static final long KEEP = -1, CLEAR = -2, RECONNECTED = Long.MIN_VALUE;
        final long reference; final String ignored;
        Decision(long reference, String ignored) { this.reference = reference; this.ignored = ignored; }
        boolean ring() { return ignored.isEmpty(); }
    }
    // KS allows 16 entity subscriptions per plugin; one stays free for the door lock.
    static final int MAX_ENTITIES = 15;
    private PluginHost host;
    private final Set<String> watched = new LinkedHashSet<>();
    private final Map<String, Long> latest = new HashMap<>();
    RingWatch(PluginHost host) { this.host = host; }
    static boolean valid(String id) { return id != null && id.length() <= 255 && id.matches("event\\.[a-z0-9_]+"); }
    /** Setup the user opened or touched keeps rings out; Setup opened by a connection failure does not. */
    static boolean setupInUse(boolean open, boolean openedByUser, boolean touched) { return open && (openedByUser || touched); }
    /** A command always replaces the viewer. A ring keeps a Setup in use and live Talk, and keeps the playing
     * viewer of the doorbell that rang again. */
    static Response respond(boolean ring, boolean setupOpen, boolean sameDoorbell, boolean talking) {
        if (!ring) return Response.OPEN;
        if (setupOpen) return Response.KEEP_SETUP;
        if (sameDoorbell) return Response.RINGING_AGAIN;
        return talking ? Response.KEEP_TALK : Response.OPEN;
    }
    /** A ring that shows a doorbell wakes the screen, also when it rings again under the screensaver. Nobody needs
     * waking while Talk or Setup is in use, and commands never wake it. */
    static boolean wakes(Response response, boolean ring, boolean wakeOnRing) {
        return ring && wakeOnRing && (response == Response.OPEN || response == Response.RINGING_AGAIN);
    }
    static Decision decide(Long previous, Map<?, ?> snapshot) {
        Object status = snapshot.get("status");
        if ("connecting".equals(status) || "disconnected".equals(status)) return new Decision(Decision.CLEAR, "HA " + status + "; the next state is the reference");
        if (!"available".equals(status) && !"unknown".equals(status)) return new Decision(Decision.KEEP, "entity " + status);
        long time = time(snapshot.get("state"));
        if (time < 0) return new Decision(previous == null && "unknown".equals(snapshot.get("state")) ? 0 : Decision.KEEP, "state " + snapshot.get("state"));
        if (previous == null || previous == Decision.RECONNECTED) return new Decision(time, "first state after subscribing or reconnecting");
        if (time <= previous) return new Decision(Decision.KEEP, "unchanged or restored event");
        Object attributes = snapshot.get("attributes");
        Object type = attributes instanceof Map ? ((Map<?, ?>) attributes).get("event_type") : null;
        if (type != null && !"ring".equals(type)) return new Decision(time, "event type " + type);
        return new Decision(time, "");
    }
    static long time(Object state) {
        if (!(state instanceof String)) return -1;
        try { return OffsetDateTime.parse((String) state).toInstant().toEpochMilli(); }
        catch (RuntimeException e) { return -1; }
    }
    synchronized void select(Collection<String> entities) {
        Set<String> wanted = new LinkedHashSet<>();
        for (String id : entities) {
            if (!valid(id) || wanted.contains(id)) continue;
            if (wanted.size() == MAX_ENTITIES) { PluginLog.info("Not watching " + id + ": at most " + MAX_ENTITIES + " ring entities"); continue; }
            wanted.add(id);
        }
        for (Iterator<String> i = watched.iterator(); i.hasNext();) {
            String id = i.next(); if (wanted.contains(id)) continue;
            i.remove(); latest.remove(id);
            if (host != null) try { host.unsubscribe("ha.entity." + id); } catch (RuntimeException ignored) {}
        }
        for (String id : wanted) {
            if (watched.contains(id) || host == null) continue;
            try { host.subscribe("ha.entity." + id); watched.add(id); PluginLog.info("Watching " + id + " for rings"); }
            catch (RuntimeException e) { PluginLog.info("Cannot watch " + id + " for rings (" + e.getClass().getSimpleName() + ")"); }
        }
    }
    /** The entity that rang, or null. */
    synchronized Ring event(String name, Map<String, Object> payload) {
        if (host == null || !name.startsWith("ks.ha.entity.")) return null;
        String id = name.substring("ks.ha.entity.".length());
        if (!watched.contains(id)) return null;
        Long previous = latest.get(id);
        Decision decision = decide(previous, payload);
        if (decision.reference == Decision.CLEAR) latest.put(id, Decision.RECONNECTED);
        else if (decision.reference >= 0) latest.put(id, decision.reference);
        if (!decision.ring()) { PluginLog.info("Ring ignored for " + id + ": " + decision.ignored); return null; }
        Object attributes = payload.get("attributes");
        Object friendly = attributes instanceof Map ? ((Map<?, ?>) attributes).get("friendly_name") : null;
        return new Ring(id, friendly instanceof String ? DisplayText.singleLine((String) friendly, 80) : "");
    }
    // Host access is already revoked at plugin stop.
    synchronized void stop() { host = null; watched.clear(); latest.clear(); }
}
