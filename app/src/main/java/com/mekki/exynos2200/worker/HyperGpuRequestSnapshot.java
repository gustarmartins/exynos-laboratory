package com.mekki.exynos2200.worker;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bounded, read-only snapshot of HyPer's active requests. */
public final class HyperGpuRequestSnapshot {
    private static final String MARKER = "****HyPerDump****";
    private static final int MAX_BYTES = 1024 * 1024;
    // HyPer pads a single-digit day on the right and does not pad the month. Keep the exact bytes:
    // the timestamp identifies the request.
    private static final Pattern ROW = Pattern.compile(
            "^(\\d{1,2}/(?:\\d{2} |\\d {2})\\d{2}:\\d{2}:\\d{2}\\.\\d+)\\s*\\|\\s*(\\d+)\\s*\\|\\s*(-?\\d+)\\s*\\|\\s*" +
            "(N/A|\\d+)\\((\\d+)\\)\\s*=>\\s*(.*?)\\s+#([^\\[\\s]+)\\[([^\\]]*)\\]\\s*$");
    private static final Pattern RESOURCE = Pattern.compile("\\[([A-Za-z0-9_]+)(\\*?)\\s+(-?\\d+)\\]");
    public final List<Entry> entries;

    /** getRequestInfo uses try_lock and returns this instead of a table when busy. */
    public static final class BusySnapshotException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        BusySnapshotException() { super("HyPer request table busy"); }
    }

    public static final class Entry {
        public final int pid, leaseMs, gpuMaxKhz, cpuMaxSelector, littleMinKhz;
        public final long requestId, ageMs;
        public final String created, resources, process, hint, acquisition;
        public final boolean containsPriorityGpu, singlePriorityGpu, containsPriorityCpu, singlePriorityCpu;
        public final boolean containsPriorityLittle,singleNeutralLittle;
        Entry(Matcher row) {
            created = row.group(1);
            pid = Integer.parseInt(row.group(2));
            requestId = Long.parseLong(row.group(3));
            leaseMs = row.group(4).equals("N/A") ? -1 : Integer.parseInt(row.group(4));
            ageMs = Long.parseLong(row.group(5));
            resources = row.group(6).trim();
            process = row.group(7);
            hint = row.group(8);
            int cursor = 0, count = 0, maximum = -1, cpuMaximum = -1, littleMinimum = -1;
            boolean priority = false, cpuPriority = false, littlePriority = false;
            Set<String> names = new HashSet<>();
            Matcher resource = RESOURCE.matcher(resources);
            while (resource.find()) {
                require(resources.substring(cursor,resource.start()).trim().isEmpty(), "unknown resource text");
                String name = resource.group(1);
                require(names.add(name), "duplicate resource");
                int value = Integer.parseInt(resource.group(3));
                boolean elevated = resource.group(2).equals("*");
                if (name.equals("GPUMaxFreq")) {
                    maximum = value;
                    priority = elevated;
                } else if (name.equals("CPUMaxFreq")) {
                    cpuMaximum = value;
                    cpuPriority = elevated;
                } else if (name.equals("CPULittleMinFreq")) {
                    littleMinimum = value;
                    littlePriority = elevated;
                }
                cursor = resource.end();
                count++;
                require(count <= 64, "resource count");
            }
            require(resources.substring(cursor).trim().isEmpty(), "unknown trailing resource");
            gpuMaxKhz = maximum;
            containsPriorityGpu = priority;
            cpuMaxSelector = cpuMaximum;
            containsPriorityCpu = cpuPriority;
            littleMinKhz = littleMinimum;
            containsPriorityLittle = littlePriority;
            singlePriorityGpu = count == 1 && priority && maximum > 0 &&
                    process.equals("android") && hint.equals("1100");
            singlePriorityCpu = count == 1 && cpuPriority && cpuMaximum > 0 &&
                    process.equals("android") && hint.equals("1100");
            singleNeutralLittle = count == 1 && !littlePriority && littleMinimum > 0 &&
                    process.equals("android") && hint.equals("N/A");
            acquisition = digest(created+"\0"+pid+"\0"+requestId+"\0"+leaseMs+"\0"+
                    resources+"\0"+process+"\0"+hint);
        }
        public OwnedGpuPriorityLease.Row ownedRow(OwnedGpuPriorityLease.Identity identity) {
            return ownedRow(identity,HyPerClockResource.GPU);
        }
        public OwnedFrequencyPriorityLease.Row ownedRow(OwnedFrequencyPriorityLease.Identity identity,
                                                        HyPerClockResource resource) {
            require(pid == identity.pid && requestId == requestId(identity.pid,identity.token),
                    "foreign request identity");
            require(resource.priority,"headroom requires the qualified range binding");
            return new OwnedFrequencyPriorityLease.Row(pid,identity.token,
                    resource==HyPerClockResource.GPU?gpuMaxKhz:cpuMaxSelector,leaseMs,
                    acquisition,resource==HyPerClockResource.GPU?singlePriorityGpu:singlePriorityCpu);
        }
    }

    private HyperGpuRequestSnapshot(List<Entry> entries) {
        this.entries = Collections.unmodifiableList(entries);
    }

    public static long requestId(int pid, int token) {
        long sum = (long) pid+token;
        require(pid > 0 && token > 0 && sum <= 46340, "positive signed32-safe own request required");
        return sum*(sum+1)/2+token;
    }

    public Entry own(OwnedGpuPriorityLease.Identity identity) {
        return request(identity.pid,identity.token);
    }

    public Entry request(int pid, int token) {
        long id = requestId(pid,token);
        for (Entry entry:entries) if (entry.requestId == id) {
            require(entry.pid == pid, "request ID collision");
            return entry;
        }
        return null;
    }

    public boolean otherPriorityGpu(OwnedGpuPriorityLease.Identity identity) {
        return otherPriority(identity,HyPerClockResource.GPU);
    }

    public boolean otherPriority(OwnedFrequencyPriorityLease.Identity identity,HyPerClockResource resource) {
        long id = requestId(identity.pid,identity.token);
        for (Entry entry:entries)
            if (entry.requestId != id && containsPriority(entry,resource)) return true;
        return false;
    }

    private static boolean containsPriority(Entry entry,HyPerClockResource resource) {
        switch(resource) {
            case GPU: return entry.containsPriorityGpu;
            case CPU_UFC: return entry.containsPriorityCpu;
            case LITTLE_HEADROOM: return entry.containsPriorityLittle;
            default: throw new IllegalArgumentException("unknown priority resource");
        }
    }

    private static int resourceValue(Entry entry,HyPerClockResource resource) {
        switch(resource) {
            case GPU: return entry.gpuMaxKhz;
            case CPU_UFC: return entry.cpuMaxSelector;
            case LITTLE_HEADROOM: return entry.littleMinKhz;
            default: throw new IllegalArgumentException("unknown frequency resource");
        }
    }

    public String otherPriorityDetails(OwnedFrequencyPriorityLease.Identity identity,
                                       HyPerClockResource resource) {
        long id = requestId(identity.pid, identity.token);
        Entry first = null; int count = 0;
        for (Entry entry : entries) {
            if (entry.requestId == id || !containsPriority(entry,resource)) continue;
            if (first == null) first = entry;
            count++;
        }
        if (first == null) return "";
        return "count=" + count + ";pid=" + first.pid + ";request=" + first.requestId +
                ";created=" + first.created + ";label=" + first.process + ";hint=" + first.hint +
                (resource.priority ? ";max=" : ";min=") + resourceValue(first,resource);
    }

    public static HyperGpuRequestSnapshot parse(String raw) {
        require(raw != null && raw.length() <= MAX_BYTES, "dump bound");
        String[] pieces = raw.split(Pattern.quote(MARKER),-1);
        require(pieces.length == 3, "one complete envelope required");
        byte[] bytes = Base64.getDecoder().decode(pieces[1].replaceAll("\\s",""));
        require(bytes.length <= MAX_BYTES, "decoded bound");
        String text = new String(bytes,StandardCharsets.UTF_8);
        require(text.indexOf('\0') < 0 && text.indexOf('\r') < 0 && text.indexOf('\uFFFD') < 0,
                "invalid dump encoding");
        if (text.startsWith("hyper busy now\n")) throw new BusySnapshotException();
        boolean started = false, closed = false;
        List<Entry> entries = new ArrayList<>();
        Set<Long> ids = new HashSet<>();
        for (String line:text.split("\n")) {
            if (!started) {
                if (line.startsWith("REQ TIME") && line.contains("REQID") && line.contains("PID"))
                    started = true;
                continue;
            }
            if (line.trim().matches("={5,}")) { closed = true; break; }
            if (line.trim().isEmpty() || line.trim().matches("-{5,}")) continue;
            Matcher row = ROW.matcher(line);
            require(row.matches(), "unknown active row");
            Entry entry = new Entry(row);
            require(ids.add(entry.requestId), "duplicate active request");
            entries.add(entry);
            require(entries.size() <= 256, "active request count");
        }
        require(started && closed, "incomplete active table");
        return new HyperGpuRequestSnapshot(entries);
    }

    static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }

    static String digest(String text) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte value:bytes) {
                hex.append(Character.forDigit((value >>> 4)&15,16));
                hex.append(Character.forDigit(value&15,16));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
