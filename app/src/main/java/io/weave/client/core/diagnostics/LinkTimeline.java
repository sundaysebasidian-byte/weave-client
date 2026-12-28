package io.weave.client.core.diagnostics;

import java.util.ArrayList;
import java.util.List;

/** Local default-network state changes, not sessions, time spent, traffic, or Wi-Fi identifiers. */
public final class LinkTimeline {
    public enum Transport { WIFI, CELLULAR, ETHERNET, MULTIPLE, VPN_ONLY, OTHER, NO_DEFAULT }
    public enum Validation { YES, NO, UNKNOWN }
    public static final class Entry {
        public final long minute;
        public final Transport transport;
        public final Validation validation;
        Entry(long minute, Transport transport, Validation validation) {
            this.minute = minute; this.transport = transport; this.validation = validation;
        }
    }
    public static final int LIMIT = 64;
    private static final int WINDOW = 7 * 24 * 60;
    private static final String HEADER = "WEAVE_LINK_TIMELINE_1\n";
    private final ArrayList<Entry> entries = new ArrayList<>();
    public List<Entry> entries() { return java.util.Collections.unmodifiableList(new ArrayList<>(entries)); }
    public boolean prune(long nowMinute) {
        // An invalid clock is not evidence that all retained observations are in the future.
        if (nowMinute < 0) return false;
        // Entries are chronological. Most callbacks are inside the retention window.
        if (entries.isEmpty() || (entries.get(0).minute > nowMinute - WINDOW
                && entries.get(entries.size() - 1).minute <= nowMinute)) return false;
        return entries.removeIf(e -> e.minute <= nowMinute - WINDOW || e.minute > nowMinute);
    }
    public boolean observe(long nowMinute, Transport transport, Validation validation) {
        if (nowMinute < 0 || transport == null || validation == null
                || (transport == Transport.NO_DEFAULT && validation != Validation.UNKNOWN)) return false;
        boolean changed = prune(nowMinute);
        Entry last = entries.isEmpty() ? null : entries.get(entries.size() - 1);
        if (last != null && last.transport == transport && last.validation == validation) return changed;
        entries.add(new Entry(nowMinute, transport, validation));
        if (entries.size() > LIMIT) entries.remove(0);
        return true;
    }
    public String encode() {
        StringBuilder s = new StringBuilder(HEADER);
        for (Entry e : entries) s.append(e.minute).append(',').append(e.transport.name()).append(',').append(e.validation.name()).append('\n');
        return s.toString();
    }
    /** An existing but malformed archive is NOT consent. Never expose a partially decoded history. */
    public static LinkTimeline decode(String text) {
        if (text == null || text.length() > 8192 || !text.startsWith(HEADER) || !text.endsWith("\n"))
            throw new IllegalArgumentException("Invalid history");
        LinkTimeline journal = new LinkTimeline();
        int start = HEADER.length();
        long previous = -1;
        while (start < text.length()) {
            if (journal.entries.size() >= LIMIT) throw new IllegalArgumentException("Oversized history");
            int end = text.indexOf('\n', start);
            int first = text.indexOf(',', start);
            int second = first < 0 ? -1 : text.indexOf(',', first + 1);
            int third = second < 0 ? -1 : text.indexOf(',', second + 1);
            if (first < 0 || first >= end || second < 0 || second >= end || third >= 0 && third < end)
                throw new IllegalArgumentException("Invalid history");
            long minute = canonicalMinute(text, start, first);
            if (minute < previous) throw new IllegalArgumentException("Invalid time");
            Transport kind = Transport.valueOf(text.substring(first + 1, second));
            Validation validation = Validation.valueOf(text.substring(second + 1, end));
            if (kind == Transport.NO_DEFAULT && validation != Validation.UNKNOWN) throw new IllegalArgumentException("Invalid state");
            journal.entries.add(new Entry(minute, kind, validation));
            previous = minute;
            start = end + 1;
        }
        return journal;
    }
    private static long canonicalMinute(String text, int start, int end) {
        if (start >= end || end - start > 1 && text.charAt(start) == '0')
            throw new IllegalArgumentException("Invalid time");
        long minute = 0;
        for (int i = start; i < end; i++) {
            int digit = text.charAt(i) - '0';
            if (digit < 0 || digit > 9 || minute > (Long.MAX_VALUE - digit) / 10)
                throw new IllegalArgumentException("Invalid time");
            minute = minute * 10 + digit;
        }
        return minute;
    }
    public static Transport transport(boolean wifi, boolean cellular, boolean ethernet, boolean vpn) {
        if ((wifi ? 1 : 0) + (cellular ? 1 : 0) + (ethernet ? 1 : 0) > 1) return Transport.MULTIPLE;
        if (wifi) return Transport.WIFI;
        if (cellular) return Transport.CELLULAR;
        if (ethernet) return Transport.ETHERNET;
        return vpn ? Transport.VPN_ONLY : Transport.OTHER;
    }
}
