package io.weave.client.core.hotspot

/** Bundle keys between the helper and `:vpn`. */
internal object HotspotWire {
    /** Raised when the helper's behaviour changes, so that an old process is not kept in use. */
    const val VERSION = 1

    const val LANES = "lanes"
    const val INTERFACE = "interface"
    const val DESCRIPTOR = "descriptor"
    const val REQUEST = "request"
    const val INET4 = "inet4"
    const val INET6 = "inet6"
    const val MTU = 1500

    const val ON = "on"
    const val UPSTREAM = "upstream"
    const val DEVICES = "devices"
    const val PROBLEM = "problem"
    const val CODE = "code"
    const val MAC = "mac"
    const val NAME = "name"
    const val ADDRESS = "address"

    const val SSID = "ssid"
    const val PASSPHRASE = "passphrase"
    const val SECURITY = "security"
    const val BLOCKED = "blocked"
}

/** Why the hotspot does not carry Weave's network. The names cross process boundaries. */
internal enum class HotspotProblem {
    /** Neither Shizuku nor root is available. */
    NO_ACCESS,
    /** Shizuku runs but the user has not allowed Weave yet. */
    NOT_ALLOWED,
    /** This Android build lacks the calls that the helper needs. */
    UNSUPPORTED,
    /** Android did not turn the hotspot on. */
    HOTSPOT_FAILED,
    /** Android kept choosing the physical network, so the hotspot was turned off. */
    BYPASSED,
    /** Android did not turn the hotspot off. Its devices have no network. */
    STUCK,
    HELPER_LOST,
    CORE,
}
