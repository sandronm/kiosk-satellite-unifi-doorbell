// SPDX-License-Identifier: Apache-2.0
package net.protectsatellite;

import java.util.*;

/** Optional additional doorbells from the "doorbells" list setting. The top-level settings stay the
 * default doorbell, so a single-doorbell setup is unchanged. A row replaces only the camera, stream and lock.
 */
final class Doorbells {
    static final String LIST = "doorbells";
    static final class Doorbell {
        final int row;
        final String label, cameraId, quality, lockEntity, ringEntity;
        Doorbell(int row, String label, String cameraId, String quality, String lockEntity, String ringEntity) {
            this.row = row; this.label = label; this.cameraId = cameraId; this.quality = quality; this.lockEntity = lockEntity; this.ringEntity = ringEntity;
        }
        boolean primary() { return row < 0; }
        /** The same doorbell: the default, or the same row with the same camera. Names may repeat. */
        boolean is(Doorbell other) { return row == other.row && cameraId.equals(other.cameraId); }
        String name() { return primary() ? "default doorbell" : label; }
    }
    static final Doorbell DEFAULT = new Doorbell(-1, "", "", "", "", "");
    private Doorbells() {}
    /** Rows with a name and a doorbell, in the user's order. Incomplete rows are skipped. */
    static List<Doorbell> rows(Map<String, Object> values) {
        List<Doorbell> rows = new ArrayList<>();
        Object list = values.get(LIST);
        if (!(list instanceof List)) return rows;
        int index = 0;
        for (Object item : (List<?>) list) {
            if (index == 32) break;
            Map<?, ?> row = item instanceof Map ? (Map<?, ?>) item : Collections.emptyMap();
            String label = DisplayText.singleLine(text(row, "label").trim(), 80), cameraId = text(row, "cameraId").trim();
            if (!label.isEmpty() && !cameraId.isEmpty())
                rows.add(new Doorbell(index, label, cameraId, text(row, "quality"), text(row, "lockEntity").trim(), text(row, "ringEntity").trim()));
            index++;
        }
        return rows;
    }
    /** The first ks:// link or remote command argument, or "" without one. */
    static String argument(Object args) {
        Object first = args instanceof List && !((List<?>) args).isEmpty() ? ((List<?>) args).get(0) : null;
        return first instanceof String ? ((String) first).trim() : "";
    }
    /** The default doorbell without an argument; else the first row named by its label, in any case, or its camera ID;
     * else the default doorbell named by its camera ID; else null. */
    static Doorbell select(Map<String, Object> values, String wanted) {
        if (wanted.isEmpty()) return DEFAULT;
        List<Doorbell> rows = rows(values);
        for (Doorbell doorbell : rows) if (doorbell.label.equalsIgnoreCase(wanted)) return doorbell;
        for (Doorbell doorbell : rows) if (doorbell.cameraId.equals(wanted)) return doorbell;
        return wanted.equals(text(values, "cameraId").trim()) ? DEFAULT : null;
    }
    /** Ring entities to watch: the default doorbell's first, then the rows', in order. */
    static List<String> ringEntities(Map<String, Object> values) {
        List<String> entities = new ArrayList<>();
        String primary = text(values, "ringEntity").trim();
        if (!primary.isEmpty()) entities.add(primary);
        for (Doorbell doorbell : rows(values)) if (!doorbell.ringEntity.isEmpty()) entities.add(doorbell.ringEntity);
        return entities;
    }
    /** The doorbell a ring entity opens, or null when none uses it any more. */
    static Doorbell ringing(Map<String, Object> values, String entity) {
        if (entity.equals(text(values, "ringEntity").trim())) return DEFAULT;
        for (Doorbell doorbell : rows(values)) if (entity.equals(doorbell.ringEntity)) return doorbell;
        return null;
    }
    /** The top-level settings with the row's camera, stream and lock, without the default's learned talkback address. */
    static Map<String, Object> effective(Map<String, Object> values, Doorbell doorbell) {
        Map<String, Object> next = new HashMap<>(values);
        if (doorbell.primary()) return next;
        next.put("cameraId", doorbell.cameraId); next.put("quality", doorbell.quality); next.put("lockEntity", doorbell.lockEntity);
        next.put("cameraAddress", "");
        return next;
    }
    /** The shown doorbell in the current settings, for example after Setup, or null when its row changed. */
    static Doorbell current(Map<String, Object> values, Doorbell shown) {
        if (shown.primary()) return DEFAULT;
        for (Doorbell doorbell : rows(values)) if (doorbell.is(shown)) return doorbell;
        return null;
    }
    private static String text(Map<?, ?> m, String key) { Object v = m.get(key); return v instanceof String ? (String) v : ""; }
}
