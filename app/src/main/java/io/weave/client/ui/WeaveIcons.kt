package io.weave.client.ui

/** Line icons for glyphs the Material set only draws as solid shapes. */
internal object WeaveIcons {
    val Alert by lazy { strokeIcon("alert", "M12 3L22 20H2Z", "M12 9v4M12 16.5v.1") }
    val Start by lazy { strokeIcon("start", "M6 3.5L19 12 6 20.5Z") }
    val Stop by lazy { strokeIcon("stop", "M5 5h14v14H5z") }
    val Globe by lazy { strokeIcon("globe", "M12 3.5a8.5 8.5 0 1 0 0 17a8.5 8.5 0 1 0 0-17z", "M3.5 12h17", "M12 3.5c-4.8 4.8-4.8 12.200 0 17c4.800-4.800 4.800-12.200 0-17z") }
    val Gauge by lazy { strokeIcon("gauge", "M5.200 18.200a8.800 8.800 0 1 1 13.600 0", "M12 13.500l4-4.500") }
    val Wifi by lazy { strokeIcon("wifi", "M3.500 9.500a12.500 12.500 0 0 1 17 0M6.500 13a8 8 0 0 1 11 0M9.500 16.400a3.800 3.800 0 0 1 5 0", "M12 19.500v.010") }
    val Schedule by lazy { strokeIcon("schedule", "M20.300 13.500a8.500 8.500 0 1 1-2.200-7.500l2.400 2.300", "M20.500 4v4.300h-4.300", "M12 7.800v4.400l2.800 1.800") }
    val Swap by lazy { strokeIcon("swap", "M4 8h14M14.500 4.500L18 8l-3.500 3.500", "M20 16H6M9.500 12.500L6 16l3.500 3.500") }
    val Radio by lazy { strokeIcon("radio", "M12 9.700a2.300 2.300 0 1 0 0 4.600a2.300 2.300 0 1 0 0-4.600z", "M7.400 7.400a6.500 6.500 0 0 0 0 9.200M16.600 7.400a6.500 6.500 0 0 1 0 9.200", "M4.500 4.500a10.600 10.600 0 0 0 0 15M19.500 4.500a10.600 10.600 0 0 1 0 15") }
    val Path by lazy { strokeIcon("path", "M6 16.500a2 2 0 1 0 0 4a2 2 0 1 0 0-4zM18 3.500a2 2 0 1 0 0 4a2 2 0 1 0 0-4z", "M8 18.500h7.500a3.250 3.250 0 0 0 0-6.500h-7a3.250 3.250 0 0 1 0-6.500H16") }
    val Grid by lazy { strokeIcon("grid", "M4.500 4.500h5.800v5.800H4.500zM13.700 4.500h5.800v5.800h-5.800zM4.500 13.700h5.800v5.800H4.500zM13.700 13.700h5.800v5.800h-5.800z") }
    val Pencil by lazy { strokeIcon("pencil", "M4 15L15.5 3.5l5 5L9 20l-6 1Z", "M13 6l5 5") }
    val Copy by lazy { strokeIcon("copy", "M8 8h12v13H8z", "M5 16H3V3h12v2") }
    val Check by lazy { strokeIcon("check", "M4 12l5 5L20 6") }
    val Cross by lazy { strokeIcon("cross", "M5 5l14 14M19 5L5 19") }
    val Next by lazy { strokeIcon("next", "M9 5l7 7-7 7") }
    val Signal by lazy { strokeIcon("signal", "M4 19v-3M9 19v-7M14 19V8M19 19V4") }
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
    val Archive by lazy { strokeIcon("archive", "M3.5 4.5h17v4h-17z", "M5 8.5v9.5a1.5 1.5 0 0 0 1.5 1.5h11a1.5 1.5 0 0 0 1.5-1.5V8.5", "M10 12.3h4") }
    val Layers by lazy { strokeIcon("layers", "M12 3.8l8.2 4.2l-8.2 4.2L3.8 8z", "M3.8 12l8.2 4.2l8.2-4.2", "M3.8 16l8.2 4.2l8.2-4.2") }
    val Rules by lazy { strokeIcon("rules", "M9 6.5h11M9 12h11M9 17.5h11", "M4.5 6.5v.01M4.5 12v.01M4.5 17.5v.01") }
    val Document by lazy { strokeIcon("document", "M7.5 3.5h6.7l4.3 4.3v11.2a1.5 1.5 0 0 1-1.5 1.5H7.5a1.5 1.5 0 0 1-1.5-1.5V5a1.5 1.5 0 0 1 1.5-1.5z", "M14 3.7V8h4.3", "M9.3 12.3h5.4M9.3 15.8h5.4") }
    val Console by lazy { strokeIcon("console", "M5 5h14a1.5 1.5 0 0 1 1.5 1.5v11a1.5 1.5 0 0 1-1.5 1.5H5a1.5 1.5 0 0 1-1.5-1.5v-11A1.5 1.5 0 0 1 5 5z", "M7.5 9.5l2.7 2.5l-2.7 2.5", "M12.8 14.7h3.7") }
    val Buoy by lazy { strokeIcon("buoy", "M12 3.8a8.2 8.2 0 1 0 0 16.4a8.2 8.2 0 1 0 0-16.4z", "M12 8.8a3.2 3.2 0 1 0 0 6.4a3.2 3.2 0 1 0 0-6.4z", "M6.2 6.2l3.5 3.5M14.3 14.3l3.5 3.5M17.8 6.2l-3.5 3.5M9.7 14.3l-3.5 3.5") }
    val Plug by lazy { strokeIcon("plug", "M9 3.5v4M15 3.5v4", "M6.5 7.5h11v4a5.5 5.5 0 0 1-11 0z", "M12 17v3.5") }
    val Branches by lazy { strokeIcon("branches", "M4 12h4.500c4 0 4-6.500 8-6.500M8.500 12h8M8.500 12c4 0 4 6.500 8 6.500", "M18.200 3.900a1.600 1.600 0 1 0 0 3.200a1.600 1.600 0 1 0 0-3.200M18.200 10.400a1.600 1.600 0 1 0 0 3.200a1.600 1.600 0 1 0 0-3.200M18.200 16.900a1.600 1.600 0 1 0 0 3.200a1.600 1.600 0 1 0 0-3.200") }
    val Bell by lazy { strokeIcon("bell", "M5.500 17h13c-1.500-1.500-1.800-3.200-1.800-6a4.700 4.700 0 0 0-9.400 0c0 2.800-.300 4.500-1.800 6z", "M10.200 19.800a2 2 0 0 0 3.600 0") }
    val Chat by lazy { strokeIcon("chat", "M6 5h12a2.500 2.500 0 0 1 2.500 2.500v6a2.500 2.500 0 0 1-2.500 2.500h-6l-4 3.500v-3.500h-2a2.500 2.500 0 0 1-2.500-2.500v-6a2.500 2.500 0 0 1 2.500-2.500z", "M8.500 10.500v.010M12 10.500v.010M15.500 10.500v.010") }
    val Play by lazy { strokeIcon("play", "M5.500 5h13a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2v-10a2 2 0 0 1 2-2z", "M10.300 9l4.700 3l-4.700 3z") }
    val People by lazy { strokeIcon("people", "M9 5a3.200 3.200 0 1 0 0 6.400a3.200 3.200 0 1 0 0-6.400z", "M3.500 19c.300-3.300 2.400-5 5.500-5s5.200 1.700 5.500 5", "M15.500 5.400a3.200 3.200 0 0 1 0 5.700M17 14.300c2 .600 3.200 2.200 3.500 4.700") }
    val Gamepad by lazy { strokeIcon("gamepad", "M8 7h8a5 5 0 0 1 4.800 6.300l-.700 2.600a2.200 2.200 0 0 1-3.700 1l-1.900-1.900h-5l-1.900 1.900a2.200 2.200 0 0 1-3.700-1l-.700-2.600a5 5 0 0 1 4.800-6.300z", "M8.500 9.700v3M7 11.200h3M15 10.200v.010M16.800 12v.010") }
    val Code by lazy { strokeIcon("code", "M8.500 7.500L4 12l4.500 4.500M15.500 7.500L20 12l-4.500 4.500M13.300 5.500l-2.600 13") }
    val Pulse by lazy { strokeIcon("pulse", "M3 12h4l2.6-6.5l4.8 13L17 12h4") }
    val Update by lazy { strokeIcon("update", "M12 4v11M7.5 10.7L12 15.2l4.5-4.5", "M5 19.8h14") }
    val Book by lazy { strokeIcon("book", "M12 6.8c-2-1.6-4.6-2-7.8-1.2v12.6c3.2-.8 5.800-.4 7.800 1.200c2-1.600 4.600-2 7.800-1.200V5.600c-3.200-.8-5.800-.4-7.800 1.200z", "M12 6.800v12.600") }
    val Swatches by lazy { strokeIcon("swatches", "M9.200 5.200a5.400 5.400 0 1 0 0 10.800a5.400 5.400 0 1 0 0-10.800z", "M14.800 8a5.400 5.400 0 1 0 0 10.800a5.400 5.400 0 1 0 0-10.800z") }
    val Report by lazy { strokeIcon("report", "M4 20h16M6.5 16.5v-5M12 16.5v-11M17.5 16.5v-8") }
    val Motion by lazy { strokeIcon("motion", "M3.5 8h9.5a2.7 2.7 0 1 0-2.7-2.7", "M3.5 12h14.2a2.8 2.8 0 1 1-2.8 2.8", "M3.5 16h6.2a2.3 2.3 0 1 1-2.3 2.3") }
    val Record by lazy {
        strokeIcon("record", "M12 3.8a8.2 8.2 0 1 0 0 16.4a8.2 8.2 0 1 0 0-16.4z", "M12 9.2a2.8 2.8 0 1 0 0 5.6a2.8 2.8 0 1 0 0-5.6z")
    }
    val Pie by lazy { strokeIcon("pie", "M10.5 4.2a8.2 8.2 0 1 0 9.3 9.3h-9.3z", "M14.2 3.6a8.2 8.2 0 0 1 6.2 6.2h-6.2z") }
    val Filter by lazy { strokeIcon("filter", "M4 7h16M7 12h10M10 17h4") }
    val Search by lazy { strokeIcon("search", "M10.5 4a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13z", "M15.2 15.2L20 20") }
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
