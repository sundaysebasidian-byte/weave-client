package io.weave.client.ui;

import io.weave.client.core.engine.NodeHealthSnapshot;
import java.util.Arrays;
import java.util.List;

/** Display-only statistics for one immutable, already-collected health snapshot. */
final class SubscriptionProbeSummary {
    final int availableNodes;
    final Integer medianLatencyMs;
    final Integer worstP95Ms;
    final int attempts;
    final int successes;

    private SubscriptionProbeSummary(int availableNodes, Integer medianLatencyMs, Integer worstP95Ms,
            int attempts, int successes) {
        this.availableNodes = availableNodes;
        this.medianLatencyMs = medianLatencyMs;
        this.worstP95Ms = worstP95Ms;
        this.attempts = attempts;
        this.successes = successes;
    }

    static SubscriptionProbeSummary fromNodes(List<NodeHealthSnapshot> nodes) {
        int available = 0;
        int attempts = 0;
        int successes = 0;
        int measuredCount = 0;
        Integer upperMedian = null;
        Integer worstP95 = null;
        for (NodeHealthSnapshot node : nodes) {
            int successful = node.getSuccessfulSamples();
            if (successful > 0) available++;
            Integer latency = node.getLatencyMs();
            if (latency != null) {
                // With only one or two measured nodes the upper median is their maximum.
                if (++measuredCount <= 2 && (upperMedian == null || latency > upperMedian)) upperMedian = latency;
            }
            Integer p95 = node.getP95LatencyMs();
            if (p95 != null && (worstP95 == null || p95 > worstP95)) worstP95 = p95;
            attempts += node.getSamples();
            successes += successful;
        }
        if (measuredCount > 2) {
            int[] measured = new int[measuredCount];
            int index = 0;
            for (NodeHealthSnapshot node : nodes) {
                Integer latency = node.getLatencyMs();
                if (latency != null) measured[index++] = latency;
            }
            upperMedian = selectUpperMedian(measured);
        }
        return new SubscriptionProbeSummary(available, upperMedian, worstP95, attempts, successes);
    }

    /** The screen needs one value, not a sorted buffer. Bound unlucky partitions before sorting. */
    private static int selectUpperMedian(int[] values) {
        int target = values.length / 2;
        int low = 0;
        int high = values.length - 1;
        int budget = 2 * (Integer.SIZE - Integer.numberOfLeadingZeros(values.length));
        while (low < high) {
            if (high - low < 16 || budget-- == 0) {
                Arrays.sort(values, low, high + 1);
                break;
            }
            int pivot = values[(low + high) >>> 1];
            int left = low;
            int right = high;
            while (left <= right) {
                while (values[left] < pivot) left++;
                while (values[right] > pivot) right--;
                if (left <= right) {
                    int swap = values[left];
                    values[left++] = values[right];
                    values[right--] = swap;
                }
            }
            if (target <= right) high = right;
            else if (target >= left) low = left;
            else break;
        }
        return values[target];
    }
}
