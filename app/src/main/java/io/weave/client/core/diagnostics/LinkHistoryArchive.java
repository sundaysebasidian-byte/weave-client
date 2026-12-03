package io.weave.client.core.diagnostics;

import java.io.IOException;

/** Neither the presence nor valid contents of a history file grant consent. Serialized by caller. */
final class LinkHistoryArchive {
    interface Storage {
        boolean hasConsent() throws IOException;
        void setConsent(boolean enabled) throws IOException;
        String readHistory() throws IOException;
        void writeHistory(String data) throws IOException;
        void eraseHistory() throws IOException;
    }
    private final Storage store;
    private boolean revokedHere;
    LinkHistoryArchive(Storage store) { this.store = store; }

    LinkTimeline load() throws IOException {
        if (revokedHere) {
            // A prior revocation may have hit a read-only or full file system; retry, never resume.
            disable();
            return null;
        }
        if (!store.hasConsent()) {
            store.eraseHistory();  // retry an incomplete wipe without reading any old observation
            return null;
        }
        String data = store.readHistory();
        return data == null ? null : LinkTimeline.decode(data);
    }

    LinkTimeline enable() throws IOException {
        LinkTimeline fresh = new LinkTimeline();
        store.writeHistory(fresh.encode()); // fresh start, never adopt an orphaned history
        store.setConsent(true);
        revokedHere = false;
        return fresh;
    }

    void disable() throws IOException {
        revokedHere = true;
        // Revoke before the wipe. A failed wipe leaves denied consent across process restarts.
        // If the consent write itself fails, still try to remove the observations.
        try {
            store.setConsent(false);
        } finally {
            store.eraseHistory();
        }
    }
}
