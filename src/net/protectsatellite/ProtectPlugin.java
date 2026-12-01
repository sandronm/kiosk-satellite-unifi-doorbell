// SPDX-License-Identifier: Apache-2.0
package net.protectsatellite;

import android.content.Context;
import android.view.View;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import me.jxl.kiosk.plugins.*;

public final class ProtectPlugin implements KioskPlugin {
    private volatile PluginHost host;
    private volatile Settings settings;
    private volatile CameraView view;
    private volatile SetupView setupView;
    private HaLocks locks;
    private RingWatch rings;
    private volatile int setupToken = -1;
    private volatile boolean setupReturnsToViewer;
    private volatile boolean setupByUser;
    private final Object configLock = new Object();
    private Map<String, Object> values;
    private int configRevision;
    private RemoteSetupAdapter remoteSetup;
    private volatile Doorbells.Doorbell shown = Doorbells.DEFAULT;
    private final AtomicInteger generation = new AtomicInteger();

    public void start(PluginHost host, Map<String, Object> values) {
        PluginLog.attach(host);
        this.host = host; settings = new Settings(values); this.values = new java.util.HashMap<>(values);
        locks = new HaLocks(host, new HaLocks.Listener() {
            public void changed(String state, boolean busy) { CameraView current = view; if (current != null) current.lockStatus(state, busy); }
            public void error(String message) { CameraView current = view; if (current != null) current.showError(message); }
        });
        locks.select(settings.lockEntity);
        rings = new RingWatch(host); rings.select(Doorbells.ringEntities(this.values));
        remoteSetup = new RemoteSetupAdapter(host, this.values, this::saveRemote);
        status("Open Protect doorbell to view or set up your connection");
    }
    public void configure(Map<String, Object> values) {
        Map<String, Object> next = TalkbackAddress.changedSelection(values, settings);
        Settings candidate = new Settings(next); hide();
        synchronized (configLock) { settings = candidate; this.values = next; configRevision++; if (!next.equals(values) && host != null) SettingsSave.apply(host, values, next); }
        remoteSetup.configured(next);
        locks.select(candidate.lockEntity);
        rings.select(Doorbells.ringEntities(next));
        status("Settings saved");
    }
    public void execute(String command, Map<String, Object> arguments) {
        PluginLog.info("Command " + command);
        if ("setup".equals(command)) { setup(""); return; } // Legacy internal alias, no separate menu action.
        if ("hide".equals(command)) { hide(); return; }
        if (!"show".equals(command)) throw new IllegalArgumentException("Unknown Protect plugin command");
        String wanted = Doorbells.argument(arguments.get("args"));
        final Doorbells.Doorbell doorbell;
        synchronized (configLock) { doorbell = Doorbells.select(values, wanted); }
        // Never open another doorbell, with its lock, for a mistyped link.
        if (doorbell == null) { PluginLog.info("No doorbell named " + wanted + "; nothing opened"); return; }
        show(doorbell, "");
    }
    private void ring(RingWatch.Ring ring) {
        final Doorbells.Doorbell doorbell;
        synchronized (configLock) { doorbell = Doorbells.ringing(values, ring.entity); }
        if (doorbell != null) show(doorbell, doorbell.primary() ? (ring.name.isEmpty() ? "Doorbell" : ring.name) : doorbell.label);
    }
    /** ringing names the doorbell that rang, or is empty for a command. */
    private void show(Doorbells.Doorbell doorbell, String ringing) {
        final Settings snapshot;
        try {
            synchronized (configLock) { snapshot = doorbell.primary() ? settings : new Settings(Doorbells.effective(values, doorbell)); }
            snapshot.requireCamera();
        } catch (Exception e) {
            String reason = Failures.describe(e, "Configure the connection before opening the viewer");
            // A ring never opens setup over the dashboard.
            if (ringing.isEmpty()) setup(reason); else PluginLog.info("Ring from " + ringing + " not shown: " + reason);
            return;
        }
        CameraView current = view;
        SetupView openSetup = setupView;
        boolean inUse = RingWatch.setupInUse(openSetup != null, setupByUser, openSetup != null && openSetup.touched());
        RingWatch.Response response = RingWatch.respond(!ringing.isEmpty(), inUse, current != null && current.playing() && doorbell.is(shown), current != null && current.talking());
        if (RingWatch.wakes(response, !ringing.isEmpty(), snapshot.wakeOnRing)) wake();
        switch (response) {
            case KEEP_SETUP: PluginLog.info("Ring from " + ringing + " ignored: Setup is open"); return;
            case RINGING_AGAIN: PluginLog.info("Ring from " + ringing + " again; viewer kept"); current.ringingAgain(ringing + " is ringing again"); return;
            case KEEP_TALK:
                PluginLog.info("Ring from " + ringing + " ignored: Talk is live");
                current.showInfo(ringing + " is ringing. Talk continues with " + (shown.primary() ? "the default doorbell" : shown.label) + "; open " + ringing + " when done.");
                return;
            default: break;
        }
        PluginLog.info((ringing.isEmpty() ? "Opening " : "Ring: opening ") + doorbell.name() + " with the " + snapshot.quality + " stream");
        hide();
        shown = doorbell;
        if (!snapshot.lockEntity.equals(locks.entity())) locks.select(snapshot.lockEntity);
        final int token = generation.get(); PluginHost h = host; if (h == null) return;
        h.showOverlay("camera", OverlaySpec.fullScreen().closeOnBack(true), new OverlayFactory() {
            public View create(Context context, KsTheme theme) {
                final CameraView[] owner = new CameraView[1];
                CameraView created = new CameraView(context, theme, snapshot,
                    () -> { if (generation.get() == token && view == owner[0]) hide(); },
                    reason -> { if (generation.get() == token && view == owner[0]) { if (!reason.isEmpty() && doorbell.primary()) remoteSetup.failed(snapshot); setup(reason, reason.isEmpty(), reason.isEmpty()); } },
                    (source, address) -> view == owner[0] && rememberAddress(source, address, token, doorbell.primary()),
                    () -> { if (generation.get() == token && view == owner[0]) locks.toggle(); },
                    (cameras, streams) -> { if (generation.get() == token && view == owner[0] && doorbell.primary()) remoteSetup.discovered(snapshot, cameras, streams); },
                    doorbell.primary());
                owner[0] = created;
                if (generation.get() != token || host == null) { created.dispose(); return created; }
                view = created; locks.refresh(); return created;
            }
            public void onDestroy(View destroyed) {
                if (destroyed instanceof CameraView) ((CameraView) destroyed).dispose();
                if (view == destroyed) { view = null; locks.cancelAction(); }
            }
            public void onThemeChanged(View changed, KsTheme theme) { if (changed instanceof CameraView) ((CameraView) changed).applyTheme(theme); }
        });
    }
    // The default overlay layer is under the screensaver: wake the screen so the ring is seen. Never on commands.
    private void wake() {
        PluginHost h = host; if (h == null) return;
        for (String command : new String[] {"screenOn", "stopScreensaver"}) {
            try { h.executeCommand(command, java.util.Collections.emptyMap(), (ok, data, error) -> { if (!ok) PluginLog.info("Ring: " + command + " failed"); }); }
            catch (RuntimeException e) { PluginLog.info("Ring: " + command + " unavailable (" + e.getClass().getSimpleName() + ")"); }
        }
    }
    // Additional doorbells talk with the current connection but never replace the default doorbell's saved address.
    private boolean rememberAddress(Settings source, String address, int token, boolean persist) {
        synchronized (configLock) {
            if (host == null || generation.get() != token) return false;
            if (!persist) return TalkbackAddress.sameConnection(source, settings);
            if (!TalkbackAddress.current(source, settings)) return false;
            if (address.equals(settings.cameraAddress)) return true;
            Map<String, Object> next = new java.util.HashMap<>(values); next.put("cameraAddress", address);
            Settings candidate = new Settings(next);
            SettingsSave.apply(host, values, next);
            values = next; settings = candidate; configRevision++;
            return true;
        }
    }
    private boolean saveRemote(Settings source, Map<String, Object> patch) {
        synchronized (configLock) {
            if (host == null || !TalkbackAddress.current(source, settings)) return false;
            if (patch.isEmpty()) return true;
            for (String key : patch.keySet()) if (!"certificatePin".equals(key) && !"certificatePinConsole".equals(key) && !"connectionState".equals(key)) return false;
            Map<String, Object> next = new java.util.HashMap<>(values); next.putAll(patch); Settings candidate = new Settings(next);
            SettingsSave.apply(host, values, next); values = next; settings = candidate; configRevision++; return true;
        }
    }
    private void setup(String reason) {
        setup(reason, false);
    }
    private void setup(String reason, boolean returnToViewer) {
        setup(reason, returnToViewer, true);
    }
    /** byUser is false only for Setup opened by a viewer's connection failure, which a ring may replace until touched. */
    private void setup(String reason, boolean returnToViewer, boolean byUser) {
        hide();
        final int token = generation.get(); final int revision; final Map<String, Object> snapshot;
        setupToken = token; setupReturnsToViewer = returnToViewer; setupByUser = byUser;
        synchronized (configLock) { revision = configRevision; snapshot = new java.util.HashMap<>(values); }
        PluginHost h = host; if (h == null) return;
        h.showOverlay("setup", OverlaySpec.fullScreen().closeOnBack(true), new OverlayFactory() {
            public View create(Context context, KsTheme theme) {
                final SetupView[] owner = new SetupView[1];
                SetupView created = new SetupView(context, theme, snapshot, reason, selected -> {
                    synchronized (configLock) {
                        if (host == null || setupView != owner[0] || generation.get() != token || configRevision != revision) return false;
                        Settings candidate = new Settings(selected);
                        SettingsSave.apply(host, values, selected);
                        values = new java.util.HashMap<>(selected); settings = candidate; configRevision++;
                        locks.select(candidate.lockEntity);
                        status("Doorbell settings saved");
                    }
                    remoteSetup.configured(selected); return true;
                }, () -> { if (setupView == owner[0]) closeSetup(token, returnToViewer); }, () -> { if (generation.get() == token && setupView == owner[0]) execute("show", java.util.Collections.emptyMap()); },
                    () -> { if (generation.get() == token && setupView == owner[0]) hide(); }, locks);
                owner[0] = created;
                if (generation.get() != token || host == null) { created.dispose(); return created; }
                setupView = created; return created;
            }
            public void onDestroy(View destroyed) {
                if (destroyed instanceof SetupView) ((SetupView) destroyed).dispose();
                if (setupView == destroyed) setupView = null;
            }
            public void onThemeChanged(View changed, KsTheme theme) { if (changed instanceof SetupView) ((SetupView) changed).applyTheme(theme); }
        });
    }
    private void closeSetup(int token, boolean returnToViewer) {
        if (generation.get() != token) return;
        if (!returnToViewer) { hide(); return; }
        // Reopen exactly the row that was shown, even when several rows share a name.
        final Doorbells.Doorbell again;
        synchronized (configLock) { again = Doorbells.current(values, shown); }
        if (again == null) hide(); else show(again, "");
    }
    private void status(String message) {
        PluginHost h = host; if (h == null) return;
        h.status(DisplayText.limit(message, 1000), false);
    }
    private void hide() {
        setupToken = -1;
        generation.incrementAndGet(); CameraView current = view; view = null;
        if (locks != null) { locks.cancelAction(); locks.closePicker(); }
        if (current != null) { current.stopTransports(); current.post(current::dispose); }
        SetupView setup = setupView; setupView = null;
        if (setup != null) { setup.cancelWork(); setup.post(setup::dispose); }
        PluginHost h = host; if (h != null) { h.hideOverlay("camera"); h.hideOverlay("setup"); }
    }
    public void onEvent(String event, Map<String, Object> payload) {
        if (event.startsWith("settings.") && remoteSetup != null) {
            final Map<String, Object> snapshot;
            synchronized (configLock) { snapshot = new java.util.HashMap<>(values); }
            if (remoteSetup.event(event, payload, snapshot)) return;
        }
        if (locks != null) locks.event(event, payload);
        RingWatch.Ring ring = rings == null ? null : rings.event(event, payload);
        if (ring != null) ring(ring);
        if ("overlay.closed".equals(event)) {
            if ("setup".equals(payload.get("key"))) closeSetup(setupToken, setupReturnsToViewer);
            else if ("camera".equals(payload.get("key")) && view != null) hide();
        }
    }
    public void stop() {
        // The SDK revokes host access before stop. Resource cleanup must not call it.
        generation.incrementAndGet(); synchronized (configLock) { PluginLog.detach(host); host = null; configRevision++; } remoteSetup.close();
        if (locks != null) locks.stop();
        if (rings != null) rings.stop();
        SetupView setup = setupView; setupView = null;
        if (setup != null) { setup.cancelWork(); setup.post(setup::dispose); }
        CameraView current = view; view = null; if (current != null) { current.stopTransports(); current.post(current::dispose); }
    }
}
