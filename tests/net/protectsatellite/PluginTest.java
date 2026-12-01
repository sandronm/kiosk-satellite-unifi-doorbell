// SPDX-License-Identifier: Apache-2.0
package net.protectsatellite;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import me.jxl.kiosk.plugins.*;

/** Plugin lifecycle/remote trigger tests; never instantiate Android views or media. */
final class PluginTest {
    static final class Host implements PluginHost {
        final List<String> messages = new CopyOnWriteArrayList<>(), logs = new CopyOnWriteArrayList<>(), subscriptions = new CopyOnWriteArrayList<>();
        public void subscribe(String event) { subscriptions.add(event); }
        public void unsubscribe(String event) { subscriptions.remove(event); }
        final List<String> commands = new CopyOnWriteArrayList<>();
        public void executeCommand(String command, Map<String, Object> arguments, CommandCallback callback) { commands.add(command); callback.onResult(true, null, null); }
        volatile Map<String, Object> saved;
        volatile OverlaySpec overlay;
        volatile String overlayKey;
        public void status(String text, boolean error) { CoreTest.check(text.length() <= 1000, "Host status length"); messages.add(text); }
        public void saveSettings(Map<String, Object> values) { saved = new HashMap<>(values); }
        public void showWindow(String title, String text, String button) { throw new AssertionError("No diagnostic windows in the release plugin"); }
        public void hideWindow() { throw new AssertionError("No legacy diagnostic windows to close"); }
        public void showOverlay(String key, OverlaySpec spec, OverlayFactory factory) { overlay = spec; overlayKey = key; }
        public void hideOverlay(String key) { overlay = null; }
        public void log(String text) {
            CoreTest.check(text.length() <= 1000 && !text.contains("test-only-key") && !text.contains("://") && !text.contains("secret"), "Logs never carry the API key, URLs or tokens");
            logs.add(text);
        }
    }
    static int run(Map<String, Object> connection) throws Exception {
        int checks = 0;
        Host h = new Host(); ProtectPlugin plugin = new ProtectPlugin();
        Map<String, Object> config = new HashMap<>(connection); config.put("vertical", 65); config.put("talkEnabled", false);
        plugin.start(h, config);
        try {
            if (h.messages.size() != 1 || !h.messages.get(0).startsWith("Open Protect doorbell")) throw new AssertionError("Startup should provide normal setup guidance only"); checks++;
            plugin.configure(config);
            if (h.saved != null) throw new AssertionError("Ordinary configure must not rewrite saved preferences"); checks++;
            plugin.execute("setup", Collections.emptyMap());
            if (h.overlay == null || !h.overlay.closeOnBack()) throw new AssertionError("Setup must use a stock dismissible overlay"); checks++;
            CoreTest.rejects(() -> plugin.execute("diagnose", Collections.emptyMap()), "Removed diagnostic command cannot run");
            plugin.execute("show", Collections.emptyMap());
            if (!"camera".equals(h.overlayKey) || h.overlay == null || h.overlay.width() != OverlaySpec.FILL || h.overlay.height() != OverlaySpec.FILL || !h.overlay.closeOnBack())
                throw new AssertionError("Camera must remain a full-screen dismissible overlay"); checks++;
            if (!h.logs.contains("Command show")) throw new AssertionError("Commands are logged for diagnostics"); checks++;
            java.lang.reflect.Method openSetup = ProtectPlugin.class.getDeclaredMethod("setup", String.class, boolean.class); openSetup.setAccessible(true);
            java.lang.reflect.Method failureSetup = ProtectPlugin.class.getDeclaredMethod("setup", String.class, boolean.class, boolean.class); failureSetup.setAccessible(true);
            java.lang.reflect.Field byUser = ProtectPlugin.class.getDeclaredField("setupByUser"); byUser.setAccessible(true);
            failureSetup.invoke(plugin, "Connection timed out; stopped audio and video", false, false);
            if (!Boolean.FALSE.equals(byUser.get(plugin))) throw new AssertionError("Setup opened by a connection failure is not in use"); checks++;
            openSetup.invoke(plugin, "", true);
            if (!Boolean.TRUE.equals(byUser.get(plugin))) throw new AssertionError("Setup opened by the user keeps rings out"); checks++;
            if (!"setup".equals(h.overlayKey)) throw new AssertionError("Viewer settings opens setup"); checks++;
            plugin.onEvent("overlay.closed", Collections.singletonMap("key", "setup"));
            if (!"camera".equals(h.overlayKey)) throw new AssertionError("Settings Back returns to configured viewer"); checks++;
            openSetup.invoke(plugin, "", true);
            java.lang.reflect.Field setupToken = ProtectPlugin.class.getDeclaredField("setupToken"); setupToken.setAccessible(true);
            java.lang.reflect.Method closeSetup = ProtectPlugin.class.getDeclaredMethod("closeSetup", int.class, boolean.class); closeSetup.setAccessible(true);
            closeSetup.invoke(plugin, setupToken.getInt(plugin), true);
            if (!"camera".equals(h.overlayKey)) throw new AssertionError("Settings Close returns to viewer"); checks++;
            // Exercise the worker persistence callback without Android media or
            // microphone APIs. The real callback receives only a validated IP.
            java.lang.reflect.Field generation = ProtectPlugin.class.getDeclaredField("generation"); generation.setAccessible(true);
            int token = ((java.util.concurrent.atomic.AtomicInteger) generation.get(plugin)).get();
            java.lang.reflect.Method remember = ProtectPlugin.class.getDeclaredMethod("rememberAddress", Settings.class, String.class, int.class, boolean.class); remember.setAccessible(true);
            if (!Boolean.TRUE.equals(remember.invoke(plugin, new Settings(config), "10.0.1.20", token, true)))
                throw new AssertionError("Current Talk destination should save without prompting"); checks++;
            if (!"10.0.1.20".equals(h.saved.get("cameraAddress")) || !config.get("apiKey").equals(h.saved.get("apiKey")) || !Integer.valueOf(65).equals(h.saved.get("vertical")))
                throw new AssertionError("Learned destination save lost unrelated settings"); checks++;
            if (h.saved.values().stream().anyMatch(v -> String.valueOf(v).startsWith("rtp://") || String.valueOf(v).startsWith("udp://")))
                throw new AssertionError("Must not save session URLs"); checks++;
            // Additional doorbells: a link argument opens a row, which talks without replacing the default's address.
            Map<String, Object> gate = new HashMap<>(); gate.put("label", "Gate"); gate.put("cameraId", "cam2"); gate.put("quality", "low"); gate.put("lockEntity", "");
            Map<String, Object> gate2 = new HashMap<>(gate); gate2.put("cameraId", "cam3");
            config.put(Doorbells.LIST, Arrays.asList(gate, gate2)); config.put("cameraAddress", "10.0.1.20"); plugin.configure(config);
            java.lang.reflect.Field shown = ProtectPlugin.class.getDeclaredField("shown"); shown.setAccessible(true);
            plugin.execute("show", Collections.singletonMap("args", Collections.singletonList("gate")));
            if (!"camera".equals(h.overlayKey) || ((Doorbells.Doorbell) shown.get(plugin)).row != 0)
                throw new AssertionError("A link argument opens the first doorbell with that name"); checks++;
            plugin.execute("show", Collections.singletonMap("args", Collections.singletonList("cam3")));
            openSetup.invoke(plugin, "", true); closeSetup.invoke(plugin, setupToken.getInt(plugin), true);
            if (!"camera".equals(h.overlayKey) || ((Doorbells.Doorbell) shown.get(plugin)).row != 1 || !((Doorbells.Doorbell) shown.get(plugin)).cameraId.equals("cam3"))
                throw new AssertionError("Setup returns to the second of two rows sharing a name"); checks++;
            plugin.execute("show", Collections.singletonMap("args", Collections.singletonList("gate")));
            if (!h.logs.contains("Opening Gate with the low stream")) throw new AssertionError("The chosen doorbell is logged"); checks++;
            token = ((java.util.concurrent.atomic.AtomicInteger) generation.get(plugin)).get();
            Settings row = new Settings(Doorbells.effective(config, Doorbells.select(config, "Gate")));
            if (!Boolean.TRUE.equals(remember.invoke(plugin, row, "10.0.1.30", token, false)) || !"10.0.1.20".equals(h.saved.get("cameraAddress")))
                throw new AssertionError("Additional doorbell Talk is allowed without saving its address over the default"); checks++;
            plugin.execute("show", Collections.singletonMap("args", Collections.singletonList("Back door")));
            if (!"camera".equals(h.overlayKey) || h.overlay == null || ((Doorbells.Doorbell) shown.get(plugin)).primary() || !h.logs.contains("No doorbell named Back door; nothing opened"))
                throw new AssertionError("Unknown doorbell names open nothing"); checks++;
            // Ring entities open their doorbell without an HA automation, but never on the state reported at subscription.
            config.put("ringEntity", "event.front"); gate2.put("ringEntity", "event.gate"); plugin.configure(config);
            if (!h.subscriptions.containsAll(Arrays.asList("ha.entity.event.front", "ha.entity.event.gate"))) throw new AssertionError("Configured ring entities are watched"); checks++;
            java.time.OffsetDateTime now = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC);
            plugin.onEvent("ks.ha.entity.event.gate", RingWatchTest.ring(now.minusHours(1).toString()));
            if (h.overlay != null) throw new AssertionError("The current ring state never opens the viewer"); checks++;
            plugin.onEvent("ks.ha.entity.event.gate", RingWatchTest.ring(now.toString()));
            if (!"camera".equals(h.overlayKey) || h.overlay == null || ((Doorbells.Doorbell) shown.get(plugin)).row != 1)
                throw new AssertionError("A new ring opens the doorbell that rang, even the second of two rows sharing a name"); checks++;
            if (!h.commands.equals(Arrays.asList("screenOn", "stopScreensaver"))) throw new AssertionError("A ring wakes the screen before opening; commands do not"); checks++;
            config.put("wakeOnRing", false); plugin.configure(config); h.commands.clear();
            plugin.onEvent("ks.ha.entity.event.gate", RingWatchTest.ring(now.plusSeconds(1).toString()));
            if (!"camera".equals(h.overlayKey) || h.overlay == null || !h.commands.isEmpty()) throw new AssertionError("Wake on ring can be turned off"); checks++;
            config.remove("ringEntity"); gate2.remove("ringEntity"); plugin.configure(config);
            if (h.subscriptions.contains("ha.entity.event.front") || h.subscriptions.contains("ha.entity.event.gate")) throw new AssertionError("Cleared ring entities are no longer watched"); checks++;
            plugin.execute("show", Collections.emptyMap());
            plugin.execute("hide", Collections.emptyMap());
            if (h.overlay != null) throw new AssertionError("Closing should remove camera overlay"); checks++;
            if (!Boolean.FALSE.equals(remember.invoke(plugin, new Settings(config), "10.0.1.99", token, true)) || !"10.0.1.20".equals(h.saved.get("cameraAddress")))
                throw new AssertionError("Cancelled viewer must reject late destination saves"); checks++;
            // Changing consoles revokes a previously accepted/manual API pin.
            config.put("console", "different-console.example"); config.put("certificatePinConsole", connection.get("console"));
            plugin.configure(config);
            if (h.saved == null || !"".equals(h.saved.get("certificatePin")) || !"".equals(h.saved.get("certificatePinConsole")))
                throw new AssertionError("Console change must revoke certificate approval"); checks++;
            if (!connection.get("apiKey").equals(h.saved.get("apiKey")) || !Integer.valueOf(65).equals(h.saved.get("vertical")))
                throw new AssertionError("Console change dropped unrelated settings/secret"); checks++;
            plugin.execute("show", Collections.emptyMap());
            if (!"setup".equals(h.overlayKey)) throw new AssertionError("Open must route an unconfigured camera to setup"); checks++;
            Host restarted = new Host(); ProtectPlugin again = new ProtectPlugin();
            again.start(restarted, connection);
            try {
                if (restarted.saved != null || restarted.messages.size() != 1)
                    throw new AssertionError("Startup must not test or change settings"); checks++;
            } finally { again.stop(); }
        } finally { plugin.stop(); }
        return checks;
    }
}
