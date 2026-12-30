package com.shoebill.gateway.records;

import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.mapper.UsageRecordMapper;
import com.shoebill.gateway.mapper.entity.UsageRecordRow;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

@Component
public class UsageRecordWriter implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(UsageRecordWriter.class);

    private final UsageRecordMapper usageRecordMapper;
    private final ArrayBlockingQueue<UsageRecordRow> queue;
    private final int batchSize;
    private final long gracefulShutdownSeconds;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong droppedCount = new AtomicLong(0L);
    private volatile Thread workerThread;

    public UsageRecordWriter(UsageRecordMapper usageRecordMapper, ShoebillProperties properties) {
        this.usageRecordMapper = usageRecordMapper;
        ShoebillProperties.RecordWriter rw = properties.recordWriter();
        this.queue = new ArrayBlockingQueue<>(rw.queueCapacity());
        this.batchSize = rw.batchSize();
        this.gracefulShutdownSeconds = rw.gracefulShutdownSeconds();
    }

    public boolean enqueue(UsageRecordRow row) {
        if (!running.get() || row == null) {
            return false;
        }
        boolean accepted = queue.offer(row);
        if (!accepted) {
            long dropped = droppedCount.incrementAndGet();
            log.error("UsageRecordWriter queue full; dropped requestId={} totalDropped={}",
                    row.getRequestId(), dropped);
        }
        return accepted;
    }

    public long getDroppedCount() {
        return droppedCount.get();
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        Thread t = Thread.ofPlatform()
                .daemon(false)
                .name("gateway-usage-writer")
                .unstarted(this::runLoop);
        this.workerThread = t;
        t.start();
        log.info("Started UsageRecordWriter (batchSize={}, gracefulShutdownSeconds={})",
                batchSize, gracefulShutdownSeconds);
    }

    private void runLoop() {
        List<UsageRecordRow> batch = new ArrayList<>(batchSize);
        while (running.get() || !queue.isEmpty()) {
            try {
                UsageRecordRow head = queue.poll(500L, TimeUnit.MILLISECONDS);
                if (head == null) {
                    continue;
                }
                batch.clear();
                batch.add(head);
                if (batchSize > 1) {
                    queue.drainTo(batch, batchSize - 1);
                }
                flushBatch(batch);
            } catch (InterruptedException ie) {
                if (!running.get()) {
                    drainRemainingSynchronously();
                    break;
                }
            } catch (Exception ex) {
                log.error("Unexpected error in UsageRecordWriter loop", ex);
            }
        }
    }

    private void drainRemainingSynchronously() {
        List<UsageRecordRow> batch = new ArrayList<>(batchSize);
        while (!queue.isEmpty()) {
            batch.clear();
            queue.drainTo(batch, batchSize);
            if (!batch.isEmpty()) {
                flushBatch(batch);
            }
        }
    }

    private void flushBatch(List<UsageRecordRow> batch) {
        if (batch.size() == 1) {
            insertOneWithLogging(batch.get(0));
            return;
        }
        try {
            usageRecordMapper.insertBatch(batch);
        } catch (Exception batchEx) {
            log.error("UsageRecordWriter batch insert failed (size={}), falling back to single inserts",
                    batch.size(), batchEx);
            for (UsageRecordRow row : batch) {
                insertOneWithLogging(row);
            }
        }
    }

    private void insertOneWithLogging(UsageRecordRow row) {
        try {
            usageRecordMapper.insert(row);
        } catch (Exception ex) {
            droppedCount.incrementAndGet();
            log.error("UsageRecordWriter single insert failed for requestId={}, dropping record",
                    row.getRequestId(), ex);
        }
    }

    @Override
    public void stop(Runnable callback) {
        try {
            if (running.compareAndSet(true, false)) {
                Thread t = this.workerThread;
                if (t != null) {
                    long deadlineMs = gracefulShutdownSeconds * 1000L;
                    t.join(deadlineMs);
                    if (t.isAlive()) {
                        log.error("UsageRecordWriter did not drain within {}s (remaining={}), interrupting",
                                gracefulShutdownSeconds, queue.size());
                        t.interrupt();
                        t.join(1000L);
                    }
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            callback.run();
        }
    }

    @Override
    public void stop() {
        stop(() -> {
        });
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return Integer.MIN_VALUE + 100;
    }
}
