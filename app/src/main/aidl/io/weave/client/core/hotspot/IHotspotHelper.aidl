package io.weave.client.core.hotspot;

import android.os.Bundle;
import android.os.IBinder;
import io.weave.client.core.hotspot.IHotspotEvents;

/** Implemented by the process that Shizuku or root starts. It never sees nodes or credentials of Weave. */
interface IHotspotHelper {
    /** Shizuku calls this when it retires the process. */
    void destroy() = 16777114;

    int version() = 1;
    /** Creates the interfaces and makes Android prefer them. Survivors of an earlier helper are kept. */
    Bundle open(IBinder owner, IHotspotEvents events, in String[] surviving, boolean ipv6) = 2;
    /** Turns the phone's own hotspot on. Results arrive as events. */
    void start() = 3;
    /** Turns it off again and gives everything back. False when Android kept the hotspot on. */
    boolean stop() = 4;
    /** Name and password of the saved hotspot, for the join code. */
    Bundle wifi() = 5;
    /** Returns false when this phone cannot keep single devices out. */
    boolean setBlocked(in String[] macs) = 6;
}
