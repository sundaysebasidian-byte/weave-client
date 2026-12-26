package io.weave.client.ui

/** The directory and the category strip use identical silhouettes at two sizes. */
internal object SettingsCategoryIcons {
    val connection = strokeIcon("setting-connection",
        "M3 7h5m4 0h9M3 17h9m4 0h5", "M12 7a2 2 0 1 1-4 0a2 2 0 1 1 4 0M16 17a2 2 0 1 1-4 0a2 2 0 1 1 4 0")
    val routing = strokeIcon("setting-routing",
        "M6 8v10a3 3 0 0 0 6 0V6a3 3 0 0 1 6 0v10",
        "M8 6a2 2 0 1 1-4 0a2 2 0 1 1 4 0M20 18a2 2 0 1 1-4 0a2 2 0 1 1 4 0")
    val protection = strokeIcon("setting-protection",
        "M12 2.5 20 6v5c0 5-3 8-8 10.5C7 19 4 16 4 11V6Z", "m8.5 11.5 2.5 2.5 4.5-5")
    val diagnostics = strokeIcon("setting-diagnostics",
        "M2 12h5l3-8 4 16 3-8h5")
    val appearance = strokeIcon("setting-appearance",
        "M12 3a9 9 0 1 0 0 18c2 0 2.8-1.4 2-3.2-.9-2.2.2-3.8 2.5-3.8H18c2 0 3-1.3 3-3 0-4.4-4-8-9-8Z",
        "M7 12v.3M9 8v.3M13 7v.3M17 9.5v.3")
    val data = strokeIcon("setting-data",
        "M4 6.5a8 3.5 0 1 0 16 0a8 3.5 0 1 0-16 0M4 6.5v11a8 3.5 0 0 0 16 0v-11M4 12a8 3.5 0 0 0 16 0")
    val help = strokeIcon("setting-help",
        "M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0", "M9 9a3 3 0 1 1 5 2.2c-1 .9-2 1.1-2 2.8M12 17v.2")
}
