/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

/**
 * TV Livre closes itself whenever it leaves the screen. The one exception is when the app itself
 * hands off to a system screen it needs to come back from — the APK installer during an update,
 * or a settings page — so those set [handingOff] just before launching.
 */
object LeaveGuard {
    @Volatile
    var handingOff: Boolean = false
}
