package edu.hse.concurrency.metrics;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

public class MetricsRegistryImpl implements MetricsRegistry {

    private final ConcurrentHashMap<MetricId, Object> metrics = new ConcurrentHashMap<>();
    private final Map<String, long[]> timerBounds = new HashMap<>();
    private final Map<Registration, RegistrationListener> listeners = new HashMap<>();
    private final Object lock = new Object();

    @Override
    public Counter counter(String name, Map<String, String> tags) {
        MetricId id = new MetricId(name, tags);
        if (!name.endsWith("_total")) {
            throw new IllegalArgumentException("Invalid counter name: " + name);
        }
        return register(id, MetricType.COUNTER, Counter.class, EventCounter::new, null);
    }

    @Override
    public Gauge gauge(String name, Map<String, String> tags) {
        MetricId id = new MetricId(name, tags);
        if (name.endsWith("_total") || name.endsWith("_seconds") || name.endsWith("_bucket")
                || name.endsWith("_count") || name.endsWith("_sum")) {
            throw new IllegalArgumentException("Invalid gauge name: " + name);
        }
        return register(id, MetricType.GAUGE, Gauge.class, AtomicGauge::new, null);
    }

    @Override
    public Timer timer(String name, Map<String, String> tags, long... upperBoundsNanos) {
        Objects.requireNonNull(upperBoundsNanos, "upperBoundsNanos");
        MetricId id = new MetricId(name, tags);
        if (!name.endsWith("_seconds")) {
            throw new IllegalArgumentException("Invalid timer name: " + name);
        }
        long[] bounds = upperBoundsNanos.clone();
        if (bounds.length < 1 || bounds.length > 20) {
            throw new IllegalArgumentException("Expected 1 to 20 timer bounds");
        }
        long previous = -1;
        for (long bound : bounds) {
            if (bound <= previous) {
                throw new IllegalArgumentException("Timer bounds must be nonnegative and strictly increasing");
            }
            previous = bound;
        }
        return register(id, MetricType.TIMER, Timer.class, () -> new HistogramTimer(bounds), bounds);
    }

    private <T> T register(MetricId id, MetricType type, Class<T> metricClass, Supplier<T> factory, long[] bounds) {
        T metric;
        List<RegistrationListener> recipients;
        synchronized (lock) {
            if (bounds != null) {
                long[] existing = timerBounds.putIfAbsent(id.name(), bounds);
                if (existing != null && !Arrays.equals(existing, bounds)) {
                    throw new IllegalArgumentException("Conflicting timer bounds: " + id.name());
                }
            }
            Object existing = metrics.get(id);
            if (existing != null) {
                return metricClass.cast(existing);
            }
            metric = factory.get();
            metrics.put(id, metric);
            recipients = List.copyOf(listeners.values());
        }
        for (RegistrationListener listener : recipients) {
            try {
                listener.onRegistration(id, type);
            } catch (RuntimeException ignored) {
            }
        }
        return metric;
    }

    @Override
    public String scrape() {
        return PrometheusFormatter.format(metrics);
    }

    @Override
    public Registration onRegistration(RegistrationListener listener) {
        Objects.requireNonNull(listener, "listener");
        Registration registration = new Registration() {
            @Override
            public void close() {
                synchronized (lock) {
                    listeners.remove(this);
                }
            }
        };
        synchronized (lock) {
            listeners.put(registration, listener);
        }
        return registration;
    }

    private static final class EventCounter implements Counter {
        private final LongAdder value = new LongAdder();

        @Override
        public void increment() {
            value.increment();
        }

        @Override
        public long count() {
            return value.sum();
        }
    }

    private static final class AtomicGauge implements Gauge {
        private final AtomicLong value = new AtomicLong();

        @Override
        public void set(long value) {
            this.value.set(value);
        }

        @Override
        public long get() {
            return value.get();
        }
    }
}
