// SPDX-License-Identifier: Apache-2.0
package net.protectsatellite;

import java.util.*;

/** Additional doorbell rows: selection, effective settings and guided setup choices. */
final class DoorbellsTest {
    static Map<String, Object> row(String label, String cameraId, String quality, String lock) {
        Map<String, Object> row = new HashMap<>(); row.put("label", label); row.put("cameraId", cameraId); row.put("quality", quality); row.put("lockEntity", lock);
        return Collections.unmodifiableMap(row);
    }
    static Map<String, Object> config() {
        Map<String, Object> values = RemoteSetupTest.config(); values.put("lockEntity", "lock.front"); values.put("cameraAddress", "10.0.1.20"); values.put("vertical", 65);
        values.put(Doorbells.LIST, Collections.unmodifiableList(Arrays.asList(row("Gate", "cam2", "high", "lock.gate"), row("", "cam3", "low", ""), row("Garden", "cam4", "low", ""), "not a row")));
        return values;
    }
    static void run() throws Exception {
        Map<String, Object> values = config();
        List<Doorbells.Doorbell> rows = Doorbells.rows(values);
        CoreTest.check(rows.size() == 2 && rows.get(0).label.equals("Gate") && rows.get(1).label.equals("Garden") && rows.get(1).row == 2, "Rows keep the user's order and skip incomplete rows");
        CoreTest.check(Doorbells.rows(RemoteSetupTest.config()).isEmpty() && Doorbells.select(RemoteSetupTest.config(), "").primary(), "Without rows show opens the default doorbell");
        CoreTest.check(Doorbells.argument(null).isEmpty() && Doorbells.argument(Collections.emptyList()).isEmpty() && Doorbells.argument(Arrays.asList(" gate ", "x")).equals("gate"), "Only the first link argument names a doorbell");
        CoreTest.check(Doorbells.select(values, "").primary(), "Show without an argument opens the default doorbell");
        CoreTest.check(Doorbells.select(values, "gate").cameraId.equals("cam2") && Doorbells.select(values, "GATE").cameraId.equals("cam2"), "A row is selected by its name in any case");
        CoreTest.check(Doorbells.select(values, "cam4").label.equals("Garden"), "A row is selected by its camera ID");
        CoreTest.check(Doorbells.select(values, "cam3") == null && Doorbells.select(values, "Back door") == null, "Unknown names and incomplete rows open nothing");
        CoreTest.check(Doorbells.select(values, "cam1").primary(), "The default doorbell can be named by its camera ID");

        Map<String, Object> effective = Doorbells.effective(values, Doorbells.select(values, "Gate"));
        Settings gate = new Settings(effective), primary = new Settings(values);
        CoreTest.check(gate.cameraId.equals("cam2") && gate.quality.equals("high") && gate.lockEntity.equals("lock.gate"), "A row overrides camera, stream and lock");
        CoreTest.check(gate.cameraAddress.isEmpty() && primary.cameraAddress.equals("10.0.1.20") && values.get("cameraAddress").equals("10.0.1.20"), "A row never uses or changes the default's learned talkback address");
        CoreTest.check(gate.console.equals(primary.console) && gate.apiKey.equals(primary.apiKey) && gate.vertical == primary.vertical && gate.talkEnabled == primary.talkEnabled, "A row keeps the connection, display and audio settings");
        CoreTest.check(Doorbells.effective(values, Doorbells.DEFAULT).equals(values), "The default doorbell uses the top-level settings unchanged");
        Map<String, Object> garden = Doorbells.effective(values, Doorbells.select(values, "Garden"));
        CoreTest.check(new Settings(garden).lockEntity.isEmpty(), "A row without a lock hides the default lock");
        Map<String, Object> bad = new HashMap<>(values); bad.put(Doorbells.LIST, Collections.singletonList(row("Bad", "cam5", "ultra", "")));
        CoreTest.rejects(() -> new Settings(Doorbells.effective(bad, Doorbells.select(bad, "Bad"))), "unsupported row stream quality");
        Map<String, Object> twins = new HashMap<>(values); twins.put(Doorbells.LIST, Arrays.asList(row("Gate", "cam2", "high", ""), row("Gate", "cam4", "low", ""), row("cam2", "cam5", "low", "")));
        List<Doorbells.Doorbell> pair = Doorbells.rows(twins);
        CoreTest.check(!pair.get(0).is(pair.get(1)) && Doorbells.current(twins, pair.get(1)).row == 1 && Doorbells.current(twins, pair.get(1)).cameraId.equals("cam4"), "Rows sharing a name stay distinct doorbells");
        CoreTest.check(Doorbells.current(twins, Doorbells.DEFAULT).primary() && Doorbells.current(values, pair.get(1)) == null, "Setup returns to the shown row, or to nothing when that row changed");
        CoreTest.check(Doorbells.select(twins, "Gate").row == 0 && Doorbells.select(twins, "cam4").row == 1 && Doorbells.select(twins, "cam2").row == 2, "Links: first matching name wins, then camera ID");
        CoreTest.check(TalkbackAddress.sameConnection(gate, primary) && !TalkbackAddress.current(gate, primary), "A row may talk on the default connection without saving into the default doorbell");

        RemoteSetupTest.Host host = new RemoteSetupTest.Host(); host.stored.putAll(values);
        SetupController.Factory factory = settings -> new SetupController.Connection() {
            public CertificateProbe.Offer certificate() { return null; }
            public List<DiscoveredCamera> cameras() { return Arrays.asList(new DiscoveredCamera("cam1", "Entrance", ""), new DiscoveredCamera("cam2", "Gate", "")); }
            public List<String> streams(String camera) { return Arrays.asList("low", "medium"); }
            public void close() {}
        };
        try (RemoteSetupAdapter adapter = new RemoteSetupAdapter(host, host.stored, RemoteSetupTest.saver(host), factory)) {
            CoreTest.check(host.ids.get(RemoteSetupAdapter.ROW_CAMERAS).isEmpty(), "Row doorbell choices start empty like the default picker");
            RemoteSetupTest.start(adapter, host, "rows", RemoteSetupAdapter.ROW_CAMERAS); RemoteSetupTest.waitFor(() -> "success".equals(host.states.get("rows")));
            CoreTest.check(host.ids.get(RemoteSetupAdapter.ROW_CAMERAS).equals(Arrays.asList("cam1", "cam2")) && host.ids.get("cameraId").equals(host.ids.get(RemoteSetupAdapter.ROW_CAMERAS)), "Refreshing a row picker discovers the same doorbells");
            CoreTest.check(host.stored.get("cameraId").equals("cam1") && host.patches.isEmpty(), "Row discovery never changes the default doorbell");
            Settings source = new Settings(Doorbells.effective(host.stored, Doorbells.select(host.stored, "Gate")));
            adapter.discovered(source, Collections.singletonList(new DiscoveredCamera("cam9", "Other", "")), Collections.singletonList("high"));
            adapter.failed(source);
            CoreTest.check(host.ids.get("quality").equals(Arrays.asList("low", "medium")) && "validated".equals(host.stored.get("connectionState")), "A row viewer cannot overwrite the default doorbell's setup state");
            host.stored.put("apiKey", "replacement-test-key"); adapter.configured(host.stored);
            CoreTest.check(host.ids.get(RemoteSetupAdapter.ROW_CAMERAS).isEmpty(), "Credential change clears row doorbell choices too");
        }
        RemoteSetupTest.Host refusing = new RemoteSetupTest.Host() {
            public void setSettingChoices(String key, String[] ids, String[] labels) {
                if (key.contains(".")) throw new IllegalArgumentException("Unknown plugin setting"); super.setSettingChoices(key, ids, labels);
            }
        };
        refusing.stored.putAll(values);
        try (RemoteSetupAdapter adapter = new RemoteSetupAdapter(refusing, refusing.stored, RemoteSetupTest.saver(refusing), factory)) {
            RemoteSetupTest.start(adapter, refusing, "plain", ""); RemoteSetupTest.waitFor(() -> "success".equals(refusing.states.get("plain")));
            CoreTest.check(refusing.ids.get("cameraId").equals(Arrays.asList("cam1", "cam2")), "A host without row choices still starts and sets up the default doorbell");
        }
    }
}
