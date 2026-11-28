package edu.hse.concurrency.metrics;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.Map;
import java.util.StringJoiner;

final class PrometheusFormatter {

    private PrometheusFormatter() {
    }

    static String format(Map<MetricId, Object> metrics) {
        var series = metrics.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(MetricId::name)))
                .toList();
        var output = new StringBuilder();
        String previousName = null;
        for (var entry : series) {
            MetricId id = entry.getKey();
            String name = id.name();
            Object metric = entry.getValue();
            if (!name.equals(previousName)) {
                String type = switch (metric) {
                    case Counter ignored -> "counter";
                    case Gauge ignored -> "gauge";
                    case HistogramTimer ignored -> "histogram";
                    default -> throw new IllegalStateException();
                };
                output.append("# TYPE ").append(name).append(' ').append(type).append('\n');
                previousName = name;
            }
            var labels = new StringJoiner(",", "{", "}").setEmptyValue("");
            id.tags().forEach((key, value) -> labels.add(key + "=\"" + escape(value) + "\""));
            switch (metric) {
                case Counter counter -> sample(output, name, labels, counter.count());
                case Gauge gauge -> sample(output, name, labels, gauge.get());
                case HistogramTimer timer -> histogram(output, name, labels, timer);
                default -> throw new IllegalStateException();
            }
        }
        return output.toString();
    }

    private static void histogram(StringBuilder output, String name, StringJoiner labels, HistogramTimer timer) {
        TimerSnapshot snapshot = timer.snapshot();
        var buckets = snapshot.cumulativeBuckets();
        for (int i = 0; i < buckets.size(); i++) {
            String bound = i == buckets.size() - 1 ? "+Inf" : seconds(timer.upperBound(i));
            var bucketLabels = new StringJoiner(",", "{", "}").merge(labels).add("le=\"" + bound + "\"");
            sample(output, name + "_bucket", bucketLabels, buckets.get(i));
        }
        sample(output, name + "_count", labels, snapshot.count());
        sample(output, name + "_sum", labels, seconds(snapshot.totalNanos()));
    }

    private static void sample(StringBuilder output, String name, StringJoiner labels, Object value) {
        output.append(name).append(labels).append(' ').append(value).append('\n');
    }

    private static String seconds(long nanos) {
        return BigDecimal.valueOf(nanos, 9).stripTrailingZeros().toPlainString();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }
}
