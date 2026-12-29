package io.weave.client.ui.update;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.BooleanSupplier;
import java.util.function.LongPredicate;
import java.util.function.LongSupplier;

/** Normalized metadata, never an installer authorization. Adapted from R009's AndroidReleasePolicy. */
public final class NextRelease {
    public static final String REPO = "sundaysebasidian-byte/weave-client", PREFIX = "weave-next-v";
    public static final String ARM64 = "arm64-v8a", X86_64 = "x86_64";
    public static final long MAX_BYTES = 96L * 1024 * 1024, INTERVAL = 86_400_000L;
    private static final Pattern VERSION = Pattern.compile("(0|[1-9][0-9]{0,5})\\.(0|[1-9][0-9]{0,5})\\.(0|[1-9][0-9]{0,5})(?:-rc([1-9][0-9]{0,5}))?");
    private static final Pattern SHA = Pattern.compile("sha256:[0-9a-f]{64}");
    public final String tag, version, name, digest, url, abi;
    public final int build;
    public final long size;

    private NextRelease(String tag, String version, int build, String name, String digest, long size, String abi) {
        this.tag = tag; this.version = version; this.build = build; this.name = name;
        this.digest = digest; this.size = size; this.abi = abi;
        this.url = "https://github.com/" + REPO + "/releases/download/" + tag + "/" + name;
    }

    static boolean eligible(String type, String id, boolean nativeAbi) {
        return "release".equals(type) && "io.weave.client.next".equals(id) && nativeAbi;
    }

    static boolean supportedAbi(String abi) {
        return ARM64.equals(abi) || X86_64.equals(abi);
    }

    static boolean due(long now, long last) {
        return now > 0 && (last <= 0 || (now >= last && now - last >= INTERVAL));
    }

    static synchronized boolean reserve(boolean manual, long now, BooleanSupplier enabled,
                                         LongSupplier last, LongPredicate persist) {
        if (!manual && !enabled.getAsBoolean()) return false;
        long previous = last.getAsLong();
        if (!manual && now > 0 && previous > now) {
            // Re-anchor the daily gate without sending a request on a clock correction.
            persist.test(now);
            return false;
        }
        if (!manual && !due(now, previous)) return false;
        // A manual check never moves the reservation back if the wall clock rolls back.
        return persist.test(Math.max(now, previous));
    }

    static boolean limited(int status, String remaining, String retryAfter) {
        return status == 429 || (status == 403 && ("0".equals(remaining) || retryAfter != null));
    }

    static NextRelease parse(String tag, boolean draft, boolean prerelease, String localVersion,
                             String name, String githubDigest, long size, String browserUrl) {
        return parse(tag, draft, prerelease, localVersion, name, githubDigest, size, browserUrl, ARM64);
    }

    static NextRelease parse(String tag, boolean draft, boolean prerelease, String localVersion,
                             String name, String githubDigest, long size, String browserUrl, String abi) {
        if (!supportedAbi(abi) || draft || !tag.startsWith(PREFIX)) return null;
        String version = tag.substring(PREFIX.length());
        Matcher target = VERSION.matcher(version), local = VERSION.matcher(localVersion);
        if (!target.matches() || !local.matches() || (target.group(4) != null) != prerelease ||
                (prerelease && local.group(4) == null)) return null;
        String prefix = "Weave-Next-" + version + "-build", suffix = "-" + abi + ".apk";
        if (!name.startsWith(prefix) || !name.endsWith(suffix)) return null;
        String code = name.substring(prefix.length(), name.length() - suffix.length());
        if (!code.matches("[1-9][0-9]{0,9}") || Long.parseLong(code) > Integer.MAX_VALUE ||
                size <= 0 || size > MAX_BYTES || !SHA.matcher(githubDigest).matches()) return null;
        NextRelease r = new NextRelease(tag, version, Integer.parseInt(code), name, githubDigest.substring(7), size, abi);
        return r.url.equals(browserUrl) ? r : null;
    }

    boolean upgrades(String installedVersion, int installedBuild) {
        Matcher a = VERSION.matcher(version), b = VERSION.matcher(installedVersion);
        return build > installedBuild && a.matches() && b.matches() && compare(a, b) >= 0;
    }

    static boolean allowedTag(String tag, String localVersion) {
        if (!tag.startsWith(PREFIX)) return false;
        Matcher target = VERSION.matcher(tag.substring(PREFIX.length())), local = VERSION.matcher(localVersion);
        return target.matches() && local.matches() && (target.group(4) == null || local.group(4) != null);
    }

    static int compareTags(String first, String second) {
        // The release feed compares many already-filtered tags. Preserve the exact
        // canonical numeric grammar and validation without two regex Matchers or substrings.
        final int start = PREFIX.length();
        if (first.length() < start) first.substring(start); // preserve the old boundary failure
        if (second.length() < start) second.substring(start);
        int a = start, b = start, order = 0;
        for (int k = 0; k < 3; k++) {
            long av = component(first, a, false), bv = component(second, b, false);
            a = (int) (av >>> 20); b = (int) (bv >>> 20);
            if (order == 0) order = Integer.compare((int) (av & 0xfffff), (int) (bv & 0xfffff));
            if (k < 2) {
                if (a >= first.length() || first.charAt(a++) != '.' ||
                        b >= second.length() || second.charAt(b++) != '.') throw invalidTag();
            }
        }
        int ar = candidateOrder(first, a), br = candidateOrder(second, b);
        return order != 0 ? order : Integer.compare(ar, br);
    }

    private static long component(String value, int start, boolean positive) {
        int end = start, result = 0;
        while (end < value.length()) {
            int digit = value.charAt(end) - '0';
            if (digit < 0 || digit > 9) break;
            if (end - start >= 6 || (end > start && value.charAt(start) == '0')) throw invalidTag();
            result = result * 10 + digit;
            end++;
        }
        if (end == start || positive && result == 0) throw invalidTag();
        return ((long) end << 20) | result;
    }

    private static int candidateOrder(String tag, int start) {
        if (start == tag.length()) return Integer.MAX_VALUE;
        if (!tag.startsWith("-rc", start)) throw invalidTag();
        long value = component(tag, start + 3, true);
        if ((int) (value >>> 20) != tag.length()) throw invalidTag();
        return (int) (value & 0xfffff);
    }

    private static IllegalArgumentException invalidTag() {
        return new IllegalArgumentException("Invalid release tag");
    }

    private static int compare(Matcher a, Matcher b) {
        for (int i = 1; i <= 4; i++) {
            int x = a.group(i) == null ? Integer.MAX_VALUE : Integer.parseInt(a.group(i));
            int y = b.group(i) == null ? Integer.MAX_VALUE : Integer.parseInt(b.group(i));
            if (x != y) return Integer.compare(x, y);
        }
        return 0;
    }
}
