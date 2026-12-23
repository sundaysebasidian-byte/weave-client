package io.weave.client.core.hotspot;

import android.os.Bundle;

oneway interface IHotspotEvents {
    void changed(in Bundle state) = 1;
}
