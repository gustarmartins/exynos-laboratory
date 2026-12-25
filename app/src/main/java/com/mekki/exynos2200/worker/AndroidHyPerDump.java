package com.mekki.exynos2200.worker;

import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.IOException;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

/** Fresh HyPer dump over Binder. The backend validates ownership. */
final class AndroidHyPerDump {
    private final BoundedFrequencyCalls calls;
    private final FrequencyStatusReadSlot readSlot;
    private final IBinder binder;

    AndroidHyPerDump(BoundedFrequencyCalls calls, FrequencyStatusReadSlot readSlot) throws Exception {
        this.calls = calls;
        this.readSlot = readSlot;
        binder = readSlot.call(calls, "HyPer service lookup", 1500, () -> (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class)
                .invoke(null, "vendor.samsung.hardware.hyper.ISehHyPer/default"));
        require(binder != null && binder.isBinderAlive(), "HyPer dump service unavailable");
    }

    String read() throws Exception {
        readSlot.requireAvailable("HyPer dump submission");
        require(binder.isBinderAlive(), "HyPer dump service died");
        ParcelFileDescriptor[] descriptors = ParcelFileDescriptor.createPipe();
        return BoundedHyPerDump.read(new BoundedHyPerDump.Pipe() {
            private final StructPollfd poll = new StructPollfd();
            private ParcelFileDescriptor writer = descriptors[1];

            private synchronized ParcelFileDescriptor takeWriter() {
                ParcelFileDescriptor owned = writer;
                writer = null;
                return owned;
            }

            @Override public void dispatch(long deadlineMs) throws Exception {
                poll.fd = descriptors[0].getFileDescriptor();
                poll.events = (short) (OsConstants.POLLIN | OsConstants.POLLHUP);
                Os.fcntlInt(poll.fd, OsConstants.F_SETFL,
                        Os.fcntlInt(poll.fd, OsConstants.F_GETFL, 0) | OsConstants.O_NONBLOCK);
                long remaining = deadlineMs - SystemClock.elapsedRealtime();
                if (remaining <= 0) throw new BoundedHyPerDump.DeadlineExceededException();
                readSlot.call(calls, "HyPer dump submission", remaining, () -> {
                    try (ParcelFileDescriptor owned = takeWriter()) {
                        if (owned == null) throw new IOException("HyPer dump submission cancelled");
                        binder.dumpAsync(owned.getFileDescriptor(), new String[0]);
                    }
                    return null;
                });
            }
            @Override public int read(byte[] buffer, int waitMs) throws Exception {
                poll.revents = 0;
                try {
                    if (Os.poll(new StructPollfd[]{poll}, waitMs) == 0) return 0;
                    require((poll.revents & (OsConstants.POLLERR | OsConstants.POLLNVAL)) == 0,
                            "invalid HyPer dump pipe");
                    int count = Os.read(poll.fd, buffer, 0, buffer.length);
                    return count == 0 ? -1 : count;
                } catch (ErrnoException error) {
                    if (error.errno == OsConstants.EINTR || error.errno == OsConstants.EAGAIN) return 0;
                    throw error;
                }
            }
            @Override public void close() throws IOException {
                try { descriptors[0].close(); }
                finally {
                    ParcelFileDescriptor unclaimed = takeWriter();
                    if (unclaimed != null) unclaimed.close();
                }
            }
        }, SystemClock::elapsedRealtime, 1024 * 1024, 3500);
    }
}
