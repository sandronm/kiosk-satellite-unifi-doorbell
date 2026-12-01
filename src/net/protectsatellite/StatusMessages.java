// SPDX-License-Identifier: Apache-2.0
package net.protectsatellite;

/** Viewer messages: errors always; information only when "Show status messages" is on, never over an error. */
final class StatusMessages {
    private StatusMessages() {}
    static boolean shown(boolean error, boolean information, boolean errorShown) { return error || information && !errorShown; }
}
