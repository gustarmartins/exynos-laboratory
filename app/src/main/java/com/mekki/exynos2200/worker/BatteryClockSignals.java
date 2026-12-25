package com.mekki.exynos2200.worker;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.FileDescriptor;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;

final class BatteryClockSignals implements AutoCloseable {
    private static final int RESYNC_BATCH_SIZE = 64;
    private final BatterySaverFileEvents saverEvents;
    private final BatterySaverStateReader saverReader;
    private final FileDescriptor socket, stopRead, stopWrite;
    private final Thread events;
    private final BatteryPowerEventFilter filter;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile boolean ended;

    BatteryClockSignals(boolean followSystemSaver, BatterySaverStateReader saverReader, Runnable changed) throws Exception {
        this.saverReader = followSystemSaver ? java.util.Objects.requireNonNull(saverReader) : null;
        String supply = null;
        try { supply = BatteryPowerEventFilter.field(BatteryClockRuntime.read(
                Paths.get("/sys/class/power_supply/battery/uevent")), "POWER_SUPPLY_NAME"); }
        catch (Exception unavailable) { /* The generic event path still performs bounded fresh reads. */ }
        filter = new BatteryPowerEventFilter(supply);
        FileDescriptor netlink = null;
        FileDescriptor[] stop = null;
        BatterySaverFileEvents registered = null;
        try {
            netlink = Os.socket(OsConstants.AF_NETLINK,
                    OsConstants.SOCK_DGRAM | OsConstants.SOCK_CLOEXEC | OsConstants.SOCK_NONBLOCK, 15);
            SocketAddress address = (SocketAddress) Class.forName("android.system.NetlinkSocketAddress")
                    .getConstructor(int.class, int.class).newInstance(0, 1);
            Os.bind(netlink, address);
            stop = Os.pipe();
            Os.fcntlInt(stop[0], OsConstants.F_SETFD, OsConstants.FD_CLOEXEC);
            Os.fcntlInt(stop[1], OsConstants.F_SETFD, OsConstants.FD_CLOEXEC);
            if (followSystemSaver) registered = new BatterySaverFileEvents(changed);
        } catch (Exception failure) {
            if (registered != null) registered.close();
            closeFd(netlink);
            if (stop != null) { closeFd(stop[0]); closeFd(stop[1]); }
            throw failure;
        }
        socket = netlink; stopRead = stop[0]; stopWrite = stop[1]; saverEvents = registered;
        events = new Thread(() -> {
            try {
                listen(changed);
            } catch (Exception failed) { /* The terminal state is published below. */ }
            finally {
                ended = true; closeFd(socket); closeFd(stopRead);
                if (!closed.get()) changed.run();
            }
        }, "exynos-battery-events");
        events.setDaemon(true); events.start();
    }

    private void listen(Runnable changed) throws Exception {
        StructPollfd source = new StructPollfd(); source.fd = socket; source.events = (short) OsConstants.POLLIN;
        StructPollfd stop = new StructPollfd(); stop.fd = stopRead; stop.events = (short) OsConstants.POLLIN;
        StructPollfd[] descriptors = {source, stop};
        byte[] buffer = new byte[8192];
        while (!closed.get()) {
            try { Os.poll(descriptors, -1); }
            catch (ErrnoException error) {
                if (error.errno == OsConstants.EINTR) continue;
                throw error;
            }
            if (closed.get() || stop.revents != 0 ||
                    (source.revents & (OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0) return;
            if (source.revents == 0) continue;
            if ((source.revents & (OsConstants.POLLIN | OsConstants.POLLERR)) == 0) return;
            int size;
            try { size = Os.read(socket, buffer, 0, buffer.length); }
            catch (ErrnoException error) {
                if (error.errno == OsConstants.EINTR) continue;
                if (error.errno == OsConstants.EAGAIN && (source.revents & OsConstants.POLLIN) != 0) continue;
                if (error.errno != OsConstants.ENOBUFS) throw error;
                resampleAfterLoss(buffer, changed);
                continue;
            }
            String message = new String(buffer, 0, size, StandardCharsets.UTF_8);
            if (filter.accept(message, android.os.SystemClock.elapsedRealtime())) changed.run();
        }
    }

    private void resampleAfterLoss(byte[] buffer, Runnable changed) throws Exception {
        if (closed.get()) return;
        filter.resetAfterLoss();
        changed.run();
        int discarded = 0;
        while (!closed.get()) {
            try {
                if (Os.read(socket, buffer, 0, buffer.length) == 0) break;
            } catch (ErrnoException error) {
                if (error.errno == OsConstants.EAGAIN) break;
                if (error.errno == OsConstants.EINTR) continue;
                if (error.errno != OsConstants.ENOBUFS) throw error;
            }
            if (++discarded == RESYNC_BATCH_SIZE) { changed.run(); discarded = 0; }
        }
        if (discarded != 0 && !closed.get()) changed.run();
    }

    BatteryClockRule.Sample sample() {
        Integer percent = null; Boolean charging = null, saver = null;
        try { percent = Integer.valueOf(BatteryClockRuntime.read(Paths.get("/sys/class/power_supply/battery/capacity")).trim()); }
        catch (Exception unavailable) { /* An unavailable sample is not zero battery. */ }
        try {
            String status = BatteryClockRuntime.read(Paths.get("/sys/class/power_supply/battery/status")).trim();
            if (status.equals("Charging") || status.equals("Full")) charging = true;
            else if (status.equals("Discharging")) charging = false;
        } catch (Exception unavailable) { /* Keep an unqualified charging state unknown. */ }
        if (saverReader != null) saver = saverReader.read();
        if (percent != null && (percent < 0 || percent > 100)) percent = null;
        return new BatteryClockRule.Sample(percent, charging, saver);
    }
    private static void closeFd(FileDescriptor fd) {
        if (fd != null) try { Os.close(fd); } catch (Exception ignored) { }
    }
    boolean followsSystemSaver() { return saverEvents != null; }
    boolean healthy() { return !closed.get() && !ended && (saverEvents == null || saverEvents.healthy()); }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        if (saverEvents != null) saverEvents.close();
        try { Os.write(stopWrite, new byte[] {1}, 0, 1); } catch (Exception ignored) { }
        closeFd(stopWrite);
        try { events.join(1000); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
