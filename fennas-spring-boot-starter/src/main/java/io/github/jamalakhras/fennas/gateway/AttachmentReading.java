package io.github.jamalakhras.fennas.gateway;

import io.github.jamalakhras.fennas.core.policy.Decision;
import io.github.jamalakhras.fennas.core.policy.Refusal;
import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentReader;
import io.github.jamalakhras.fennas.core.redact.AttachmentReaders;
import io.github.jamalakhras.fennas.core.redact.AttachmentSettings;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.Cover;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.providers.ChatRequest;
import io.micrometer.core.instrument.Metrics;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class AttachmentReading implements AutoCloseable {

    record Read(Map<String, AttachmentText> texts, @Nullable Decision refusal, Instant deadline) {}

    record Covered(List<Attachment> attachments, @Nullable Decision refusal) {}

    private record Done<T>(Map<String, T> results, @Nullable Decision refusal) {}

    private record CachedReading(AttachmentText text, long weight) {}

    private static final int CACHED_FILES = 1_024;
    private static final int MAX_CACHED_READING_WORDS = 50_000;
    private static final long MAX_CACHED_WORDS = 500_000;
    private static final long MAX_CACHED_READING_WEIGHT = 1_000_000;
    private static final long MAX_CACHED_WEIGHT = 8_000_000;
    private static final long WARNING_INTERVAL = Duration.ofMinutes(1).toNanos();

    private static final Logger log = LoggerFactory.getLogger(AttachmentReading.class);

    private final @Nullable AttachmentReader reader;
    private final @Nullable ThreadPoolExecutor pool;
    private final int threads;
    private final int perTenant;
    private final Semaphore free;
    private final Duration maxReadTime;
    private final Map<String, AtomicInteger> held = new ConcurrentHashMap<>();
    private final Map<String, Long> warnings = new ConcurrentHashMap<>();
    private final LinkedHashMap<String, CachedReading> cache = new LinkedHashMap<>(16, 0.75f, true);
    private long cachedWords;
    private long cachedWeight;

    AttachmentReading(AttachmentReader reader, int threads, Duration maxReadTime) {
        this(
                reader,
                threads,
                maxReadTime,
                new ThreadPoolExecutor(
                        threads,
                        threads,
                        0,
                        TimeUnit.MILLISECONDS,
                        new LinkedBlockingQueue<>(),
                        Thread.ofPlatform().name("fennas-reader-", 1).daemon().factory()));
    }

    AttachmentReading(
            @Nullable AttachmentReader reader, int threads, Duration maxReadTime, @Nullable ThreadPoolExecutor pool) {
        this.reader = reader;
        this.pool = pool;
        this.threads = threads;
        this.perTenant = Math.max(1, threads / 2);
        this.free = new Semaphore(threads);
        this.maxReadTime = maxReadTime;
    }

    static AttachmentReading none() {
        return new AttachmentReading(null, 1, Duration.ofSeconds(30), null);
    }

    private @Nullable AttachmentText cached(String key) {
        synchronized (cache) {
            CachedReading reading = cache.get(key);
            return reading == null ? null : reading.text();
        }
    }

    private void remember(String key, AttachmentText text) {
        if (text.words().size() > MAX_CACHED_READING_WORDS) {
            return;
        }
        long weight = cacheWeight(text);
        if (weight > MAX_CACHED_READING_WEIGHT) {
            return;
        }
        synchronized (cache) {
            CachedReading replaced = cache.put(key, new CachedReading(text, weight));
            if (replaced != null) {
                cachedWords -= replaced.text().words().size();
                cachedWeight -= replaced.weight();
            }
            cachedWords += text.words().size();
            cachedWeight += weight;
            Iterator<CachedReading> oldest = cache.values().iterator();
            while (cache.size() > CACHED_FILES || cachedWords > MAX_CACHED_WORDS || cachedWeight > MAX_CACHED_WEIGHT) {
                CachedReading removed = oldest.next();
                cachedWords -= removed.text().words().size();
                cachedWeight -= removed.weight();
                oldest.remove();
            }
        }
    }

    private static long cacheWeight(AttachmentText text) {
        // Charge UTF-16 units even when several parts share a String, and charge empty parts and candidates too.
        long weight =
                text.words().stream().mapToLong(word -> word.text().length()).sum();
        for (List<String> candidate : text.candidates()) {
            weight += 1L + candidate.size();
            for (String part : candidate) {
                weight += part.length();
                if (weight > MAX_CACHED_READING_WEIGHT) {
                    return weight;
                }
            }
            if (weight > MAX_CACHED_READING_WEIGHT) {
                break;
            }
        }
        return weight;
    }

    static AttachmentReading open(AttachmentProperties properties) {
        if (!properties.enabled()) {
            log.info("Native attachment OCR beta is disabled; attachments requiring inspection will be refused");
            return none();
        }
        Optional<AttachmentReaders> readers =
                ServiceLoader.load(AttachmentReaders.class).findFirst();
        if (readers.isEmpty()) {
            log.warn("Native attachment OCR beta is enabled, but no reader is installed;"
                    + " attachments requiring inspection will be refused");
            return none();
        }
        log.warn("Native attachment OCR beta is enabled for this gateway; use only trusted image sources");
        AttachmentSettings settings = properties.settings();
        AttachmentReader reader = readers.get().open(settings);
        log.info("Reading attachments on {} threads, in {}", settings.threads(), properties.languages());
        return new AttachmentReading(reader, settings.threads(), properties.maxReadTime());
    }

    Read read(String tenant, List<Attachment> attachments, @Nullable String dataClass) {
        Instant deadline = Instant.now().plus(maxReadTime);
        if (attachments.isEmpty()) {
            return new Read(Map.of(), null, deadline);
        }
        ThreadPoolExecutor workers = pool;
        AttachmentReader engine = reader;
        if (workers == null || engine == null) {
            return new Read(Map.of(), noReader(attachments.getFirst(), dataClass), deadline);
        }
        Map<String, AttachmentText> texts = new LinkedHashMap<>();
        List<Attachment> unread = new ArrayList<>();
        for (Attachment attachment : attachments) {
            AttachmentText cached = cached(key(tenant, attachment));
            if (cached == null) {
                unread.add(attachment);
            } else {
                texts.put(attachment.path(), cached);
            }
        }
        if (unread.isEmpty()) {
            return new Read(texts, null, deadline);
        }
        Done<AttachmentText> done = run(workers, tenant, unread, deadline, dataClass, attachment -> {
            AttachmentText text = engine.read(attachment, deadline);
            remember(key(tenant, attachment), text);
            return text;
        });
        if (done.refusal() != null) {
            return new Read(Map.of(), done.refusal(), deadline);
        }
        texts.putAll(done.results());
        return new Read(texts, null, deadline);
    }

    Covered cover(String tenant, List<ChatRequest.Covering> coverings, Instant deadline, @Nullable String dataClass) {
        ThreadPoolExecutor workers = pool;
        AttachmentReader engine = reader;
        List<Attachment> attachments =
                coverings.stream().map(ChatRequest.Covering::attachment).toList();
        if (workers == null || engine == null) {
            return new Covered(List.of(), noReader(attachments.getFirst(), dataClass));
        }
        Map<String, List<Cover>> covers = new HashMap<>();
        for (ChatRequest.Covering covering : coverings) {
            covers.put(covering.attachment().path(), covering.covers());
        }
        Done<Attachment> done = run(
                workers,
                tenant,
                attachments,
                deadline,
                dataClass,
                attachment ->
                        engine.cover(attachment, Objects.requireNonNull(covers.get(attachment.path())), deadline));
        if (done.refusal() != null) {
            return new Covered(List.of(), done.refusal());
        }
        return new Covered(List.copyOf(done.results().values()), null);
    }

    private <T> Done<T> run(
            ThreadPoolExecutor workers,
            String tenant,
            List<Attachment> attachments,
            Instant deadline,
            @Nullable String dataClass,
            Function<Attachment, T> work) {
        AtomicInteger count = held.computeIfAbsent(tenant, name -> new AtomicInteger());
        if (count.incrementAndGet() > perTenant) {
            count.decrementAndGet();
            throw busy(
                    tenant,
                    "Tenant '" + tenant + "' holds " + perTenant + " of the " + threads
                            + " readers of images and PDFs");
        }
        if (!free.tryAcquire()) {
            count.decrementAndGet();
            throw allBusy(tenant);
        }
        Job<T> job = new Job<>(attachments, deadline, dataClass, count, work);
        Future<Done<T>> future;
        try {
            future = workers.submit(job);
        } catch (RejectedExecutionException e) {
            job.release();
            throw allBusy(tenant);
        }
        return await(future, job, dataClass, deadline);
    }

    private <T> Done<T> await(Future<Done<T>> future, Job<T> job, @Nullable String dataClass, Instant deadline) {
        try {
            long remaining =
                    Math.max(0, Duration.between(Instant.now(), deadline).toNanos());
            return future.get(remaining, TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            return giveUp(future, job);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return giveUp(future, job);
        } catch (ExecutionException e) {
            log.warn(
                    "Reading an image or PDF failed with {}",
                    Objects.requireNonNull(e.getCause()).getClass().getName());
            return refused(unreadable(job.current(), dataClass));
        }
    }

    private <T> Done<T> giveUp(Future<Done<T>> future, Job<T> job) {
        future.cancel(true);
        if (!job.started()) {
            job.release();
        }
        return refused(outOfTime(job.current()));
    }

    private GatewayException allBusy(String tenant) {
        return busy(tenant, "All " + threads + " readers of images and PDFs are busy");
    }

    private GatewayException busy(String tenant, String warning) {
        Metrics.counter(GatewayMetrics.ATTACHMENTS_BUSY, "tenant", tenant).increment();
        long now = System.nanoTime();
        Long warned = warnings.get(warning);
        if (warned == null || now - warned >= WARNING_INTERVAL) {
            warnings.put(warning, now);
            log.warn(warning);
        }
        return GatewayException.readerBusy();
    }

    private static <T> Done<T> refused(Decision decision) {
        return new Done<>(Map.of(), decision);
    }

    private static String forClass(@Nullable String dataClass) {
        return dataClass == null ? "" : " for data class '" + dataClass + "'";
    }

    private static String where(Attachment attachment) {
        return attachment.kind() + " at '" + Decision.quote(attachment.path()) + "'";
    }

    private static Decision noReader(Attachment attachment, @Nullable String dataClass) {
        return Decision.deny(
                Refusal.POLICY_DENIED,
                "This gateway cannot read the " + where(attachment)
                        + " because no attachment reader is active, so this policy refuses it" + forClass(dataClass));
    }

    private static Decision unreadable(Attachment attachment, @Nullable String dataClass) {
        return Decision.deny(
                Refusal.POLICY_DENIED,
                "Fennas cannot read the " + where(attachment) + ", so this policy refuses it" + forClass(dataClass));
    }

    private Decision outOfTime(Attachment attachment) {
        return Decision.deny(
                Refusal.REDACTION_TIMEOUT,
                "Fennas could not finish reading the " + where(attachment) + " within "
                        + maxReadTime.toString().substring(2).toLowerCase(Locale.ROOT) + ", so it was not sent");
    }

    private static String key(String tenant, Attachment attachment) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((attachment.mediaType() + "\n" + attachment.data()).getBytes(StandardCharsets.UTF_8));
            return tenant + "\n" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        ThreadPoolExecutor workers = pool;
        if (workers != null) {
            workers.shutdownNow();
        }
        AttachmentReader engine = reader;
        if (engine != null) {
            engine.close();
        }
    }

    private final class Job<T> implements Callable<Done<T>> {

        private final List<Attachment> attachments;
        private final Instant deadline;
        private final @Nullable String dataClass;
        private final AtomicInteger count;
        private final Function<Attachment, T> work;
        private final AtomicBoolean released = new AtomicBoolean();
        private volatile boolean started;
        private volatile Attachment current;

        Job(
                List<Attachment> attachments,
                Instant deadline,
                @Nullable String dataClass,
                AtomicInteger count,
                Function<Attachment, T> work) {
            this.attachments = attachments;
            this.deadline = deadline;
            this.dataClass = dataClass;
            this.count = count;
            this.work = work;
            this.current = attachments.getFirst();
        }

        Attachment current() {
            return current;
        }

        boolean started() {
            return started;
        }

        void release() {
            if (released.compareAndSet(false, true)) {
                count.decrementAndGet();
                free.release();
            }
        }

        @Override
        public Done<T> call() {
            started = true;
            try {
                return workAll();
            } finally {
                release();
            }
        }

        private Done<T> workAll() {
            Map<String, T> results = new LinkedHashMap<>();
            for (Attachment attachment : attachments) {
                current = attachment;
                if (Thread.interrupted() || !Instant.now().isBefore(deadline)) {
                    return refused(outOfTime(attachment));
                }
                try {
                    results.put(attachment.path(), work.apply(attachment));
                } catch (UnreadableAttachmentException e) {
                    return refused(refusal(attachment, e));
                } catch (Throwable e) {
                    log.warn(
                            "Reading an image or PDF failed with {}",
                            e.getClass().getName());
                    return refused(unreadable(attachment, dataClass));
                }
            }
            return new Done<>(results, null);
        }

        private Decision refusal(Attachment attachment, UnreadableAttachmentException e) {
            return switch (e.reason()) {
                case UNREADABLE -> unreadable(attachment, dataClass);
                case TOO_LARGE ->
                    Decision.deny(
                            Refusal.TOO_LARGE, "The " + where(attachment) + " exceeds the attachment size limits");
                case OUT_OF_TIME -> outOfTime(attachment);
            };
        }
    }
}
