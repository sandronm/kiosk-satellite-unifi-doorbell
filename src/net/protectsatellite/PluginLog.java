// SPDX-License-Identifier: Apache-2.0
package net.protectsatellite;

import me.jxl.kiosk.plugins.PluginHost;

/** The only route to the KS plugin log. Callers pass labels, codecs, counts, host:port and
 * Failures.describe() text: never API keys, tokens, stream or session URLs, or raw exception messages.
 */
final class PluginLog {
    private static volatile PluginHost host;
    private PluginLog() {}
    static void attach(PluginHost next) { host = next; }
    static void detach(PluginHost old) { if (host == old) host = null; }
    static void info(String message) {
        PluginHost h = host; if (h == null) return;
        try { h.log(clean(message)); } catch (RuntimeException | LinkageError ignored) { /* Revoked or older host. */ }
    }
    static void failure(String what, Exception e, String reason) { info(what + ": " + reason + " (" + e.getClass().getSimpleName() + ")"); }
    /** Defence in depth: a URL can carry a stream token, so none reaches the log. */
    static String clean(String message) {
        return DisplayText.singleLine(message.replaceAll("(?i)\\b[a-z][a-z0-9+.-]*://\\S*", "<url>"), 1000);
    }
}
