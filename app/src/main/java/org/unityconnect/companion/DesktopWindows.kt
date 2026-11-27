package org.unityconnect.companion

/** Display-local window policy. The physical phone display must never be targeted. */
internal fun desktopWindowModeCommand(displayId: Int, mode: Int? = null): List<String> {
 require(displayId > 0) { "Desktop windowing requires a virtual display" }
 require(mode == null || mode in setOf(0, 1, 5))
 val command = mutableListOf("/system/bin/wm", if (mode == null) "get-display-windowing-mode" else "set-display-windowing-mode", "-d", displayId.toString())
 if (mode != null) command.add(mode.toString())
 return command
}

internal fun desktopWindowMode(response: String): Int = when {
 response.contains("mode=freeform") -> 5
 response.contains("mode=fullscreen") -> 1
 response.contains("mode=undefined") -> 0
 else -> error("Android did not report the virtual display's windowing mode")
}
