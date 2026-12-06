package io.weave.client.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Paired JVM comparison of the old re-scan and current plan. No Compose, device or frame claims. */
public class LocalizedTemplateBench {
    private static final Pattern SLOT = Pattern.compile("[{]([A-Za-z_][A-Za-z0-9_]*)[}]");
    private static final int ROUNDS = 9;
    private static volatile long sink;

    private static String value(String slot) { return "数据{" + slot + "}·☎"; }

    private static String scan(String template) {
        Matcher m = SLOT.matcher(template);
        if (!m.find()) return template;
        StringBuilder text = new StringBuilder(template.length());
        int start = 0;
        do {
            text.append(template, start, m.start()).append(value(m.group(1)));
            start = m.end();
        } while (m.find());
        return text.append(template, start, template.length()).toString();
    }

    public static void main(String[] argv) throws Exception {
        List<String> rows = Files.readAllLines(Path.of(argv[0]));
        String[] keys = new String[rows.size()];
        Map<String,String> sources = new HashMap<>();
        Map<String,LocalizedTemplate> plans = new ConcurrentHashMap<>();
        for (int i = 0; i < keys.length; i++) {
            String key = Integer.toString(i);
            String source = new String(Base64.getDecoder().decode(rows.get(i)), UTF_8);
            keys[i] = key; sources.put(key, source);
            LocalizedTemplate plan = new LocalizedTemplate(source);
            plans.put(key, plan);
            if (!scan(source).equals(plan.render(LocalizedTemplateBench::value))) throw new AssertionError(i);
        }
        long[] old = new long[ROUNDS], fresh = new long[ROUNDS];
        for (int i = -4; i < ROUNDS; i++) {
            boolean oldFirst = (i & 1) == 0;
            for (int which = 0; which < 2; which++) {
                boolean oldRun = (which == 0) == oldFirst;
                long hash = 0, then = System.nanoTime();
                for (int pass = 0; pass < 60; pass++) for (String key : keys) {
                    String out = oldRun ? scan(sources.get(key)) : plans.computeIfAbsent(key,
                        k -> new LocalizedTemplate(sources.get(k))).render(LocalizedTemplateBench::value);
                    hash += out.hashCode();
                }
                long elapsed = System.nanoTime() - then;
                sink = hash;
                if (i >= 0) (oldRun ? old : fresh)[i] = elapsed;
            }
        }
        Arrays.sort(old); Arrays.sort(fresh);
        System.out.printf("templates=%d calls/round=%d rounds=%d median_ms before=%.3f after=%.3f%n",
                keys.length, keys.length*60, ROUNDS, old[ROUNDS/2]/1e6, fresh[ROUNDS/2]/1e6);
    }
}
