package io.weave.client.ui

/** Line icons for glyphs the Material set only draws as solid shapes. */
internal object WeaveIcons {
    val Eye by lazy {
        strokeIcon(
            "eye",
            "M2.5 12c2.4-4.2 5.6-6.3 9.5-6.3s7.1 2.1 9.5 6.3c-2.4 4.2-5.6 6.3-9.5 6.3S4.9 16.2 2.5 12z",
            "M12 9.2a2.8 2.8 0 1 0 0 5.6a2.8 2.8 0 1 0 0-5.6z",
        )
    }
    val Shapes by lazy {
        strokeIcon("shapes", "M12 3.5l4.2 7H7.8z", "M4.5 14h5.5v5.5H4.5z", "M17 13.8a2.9 2.9 0 1 0 0 5.8a2.9 2.9 0 1 0 0-5.8z")
    }
    val AppLimit by lazy {
        strokeIcon(
            "app-limit",
            "M17.5 9V5a2 2 0 0 0-2-2h-7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h3",
            "M17 12.6a4 4 0 1 0 0 8a4 4 0 1 0 0-8zM14.3 13.9l5.5 5.5M11 6h2",
        )
    }
    val Report by lazy { strokeIcon("report", "M4 20h16M6.5 16.5v-5M12 16.5v-11M17.5 16.5v-8") }
    val Motion by lazy { strokeIcon("motion", "M3.5 8h9.5a2.7 2.7 0 1 0-2.7-2.7", "M3.5 12h14.2a2.8 2.8 0 1 1-2.8 2.8", "M3.5 16h6.2a2.3 2.3 0 1 1-2.3 2.3") }
    val Record by lazy {
        strokeIcon("record", "M12 3.8a8.2 8.2 0 1 0 0 16.4a8.2 8.2 0 1 0 0-16.4z", "M12 9.2a2.8 2.8 0 1 0 0 5.6a2.8 2.8 0 1 0 0-5.6z")
    }
    val Pie by lazy { strokeIcon("pie", "M10.5 4.2a8.2 8.2 0 1 0 9.3 9.3h-9.3z", "M14.2 3.6a8.2 8.2 0 0 1 6.2 6.2h-6.2z") }
    val Filter by lazy { strokeIcon("filter", "M4 7h16M7 12h10M10 17h4") }
    val Servers by lazy {
        strokeIcon(
            "servers",
            "M5.5 4.5h13a1.5 1.5 0 0 1 1.5 1.5v3a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 9V6a1.5 1.5 0 0 1 1.5-1.5z",
            "M5.5 13.5h13a1.5 1.5 0 0 1 1.5 1.5v3a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 18v-3a1.5 1.5 0 0 1 1.5-1.5z",
            "M7.5 7.5v.01M7.5 16.5v.01",
        )
    }
    val Apps by lazy {
        strokeIcon(
            "apps",
            "M6.0 4.5h3a1.5 1.5 0 0 1 1.5 1.5v3a1.5 1.5 0 0 1-1.5 1.5h-3a1.5 1.5 0 0 1-1.5-1.5v-3a1.5 1.5 0 0 1 1.5-1.5z",
            "M6.0 13.5h3a1.5 1.5 0 0 1 1.5 1.5v3a1.5 1.5 0 0 1-1.5 1.5h-3a1.5 1.5 0 0 1-1.5-1.5v-3a1.5 1.5 0 0 1 1.5-1.5z",
            "M15.0 4.5h3a1.5 1.5 0 0 1 1.5 1.5v3a1.5 1.5 0 0 1-1.5 1.5h-3a1.5 1.5 0 0 1-1.5-1.5v-3a1.5 1.5 0 0 1 1.5-1.5z",
            "M15.0 13.5h3a1.5 1.5 0 0 1 1.5 1.5v3a1.5 1.5 0 0 1-1.5 1.5h-3a1.5 1.5 0 0 1-1.5-1.5v-3a1.5 1.5 0 0 1 1.5-1.5z",
        )
    }
    val EyeOff by lazy {
        strokeIcon(
            "eye-off",
            "M6.7 7C5 8.1 3.6 9.8 2.5 12c2.4 4.2 5.6 6.3 9.5 6.3c1.8 0 3.4-.4 4.8-1.3",
            "M10 5.9c.6-.1 1.3-.2 2-.2c3.9 0 7.1 2.1 9.5 6.3c-.7 1.2-1.4 2.2-2.3 3.1",
            "M10 10a2.8 2.8 0 0 0 4 4M4 4l16 16",
        )
    }
    val Shield by lazy { strokeIcon("shield", "M12 3.2l7.3 2.7v5.4c0 4.5-3 7.8-7.3 9.5c-4.3-1.7-7.3-5-7.3-9.5V5.9z", "M8.9 12l2.2 2.2l4-4.2") }
    val Timer by lazy { strokeIcon("timer", "M12 6a7.5 7.5 0 1 0 0 15a7.5 7.5 0 1 0 0-15z", "M12 10v3.6M9.8 2.8h4.4") }
    val Info by lazy { strokeIcon("info", "M12 3.5a8.5 8.5 0 1 0 0 17a8.5 8.5 0 1 0 0-17z", "M12 11.2v4.8M12 8v.01") }
    val Lock by lazy {
        strokeIcon(
            "lock",
            "M7 10.5h10a2 2 0 0 1 2 2V18a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-5.5a2 2 0 0 1 2-2z",
            "M8 10.5V8a4 4 0 0 1 8 0v2.5M12 14.5v1.5",
        )
    }
    val Bolt by lazy { strokeIcon("bolt", "M13 3L5.5 13.5H11.5L11 21l7.5-10.5H12.5z") }
    val Gear by lazy {
        strokeIcon(
            "gear",
            "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6z",
            "M12 5.5a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13z",
            "M12 2.8v2.7M12 18.5v2.7M2.8 12h2.7M18.5 12h2.7M5.5 5.5l1.9 1.9M16.6 16.6l1.9 1.9M5.5 18.5l1.9-1.9M16.6 7.4l1.9-1.9",
        )
    }
    val CloudDown by lazy {
        strokeIcon(
            "cloud-down",
            "M8 17.5H6.8a4.3 4.3 0 0 1-.6-8.5a6 6 0 0 1 11.5 1.2a3.7 3.7 0 0 1-.4 7.3H16",
            "M12 12v7.5M9.3 17l2.7 2.7l2.7-2.7",
        )
    }
    val Policy by lazy {
        strokeIcon("policy", "M12 3.2l7.3 2.7v5.4c0 4.5-3 7.8-7.3 9.5c-4.3-1.7-7.3-5-7.3-9.5V5.9z", "M9 10h6M9 13.6h4")
    }
    val Sparkle by lazy {
        strokeIcon("sparkle", "M10.5 5.5l1.8 4.7l4.7 1.8l-4.7 1.8l-1.8 4.7l-1.8-4.7L4 12l4.7-1.8z", "M18.5 3.5v4M16.5 5.5h4")
    }
}
