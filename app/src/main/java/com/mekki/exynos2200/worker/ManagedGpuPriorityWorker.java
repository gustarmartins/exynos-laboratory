package com.mekki.exynos2200.worker;

import android.os.FileObserver;
import android.os.Process;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

public final class ManagedGpuPriorityWorker {
    private final Path root, sessionRoot;
    private final String boot, session;
    private final int pid;
    private final long birth;
    private final Map<Long,ManagedGpuPriorityIntent> seen = new LinkedHashMap<>();
    private final Semaphore changed = new Semaphore(0);
    private FileObserver observer;
    private ManagedGpuPriorityIntent latest;
    private OwnedGpuPriorityLease.Identity binding;

    private ManagedGpuPriorityWorker(Path root, String boot, String session) throws Exception {
        require(Process.myUid()==0,"root worker required");
        require(boot.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}") &&
                session.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"),"session arguments");
        require(root.isAbsolute() && root.normalize().equals(root) &&
                root.toRealPath().equals(root) && Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS),
                "module state directory");
        this.root=root;
        this.boot=boot;
        this.session=session;
        this.pid=Process.myPid();
        this.birth=birth(pid);
        sessionRoot=root.resolve("gpu-sessions").resolve(session);
        require(Files.isDirectory(sessionRoot,LinkOption.NOFOLLOW_LINKS) &&
                sessionRoot.toRealPath().equals(sessionRoot),"prepared session required");
        require(read(Paths.get("/proc/sys/kernel/random/boot_id")).trim().equals(boot),"boot changed");
        desired();
    }

    private static String read(Path path) throws Exception {
        try(InputStream in=Files.newInputStream(path);
            ByteArrayOutputStream output=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[4096];
            int count;
            while((count=in.read(buffer))!=-1) {
                require(output.size()+count<=65536,"module document bound");
                output.write(buffer,0,count);
            }
            return new String(output.toByteArray(),StandardCharsets.UTF_8);
        }
    }

    private static long birth(int pid) throws Exception {
        String stat=read(Paths.get("/proc/"+pid+"/stat")).trim();
        require(stat.startsWith(pid+" (") && stat.contains(") "),"worker stat");
        return Long.parseLong(stat.substring(stat.lastIndexOf(") ")+2).split("\\s+")[19]);
    }

    private OwnedGpuPriorityLease.Desired desired() throws Exception {
        require(read(Paths.get("/proc/sys/kernel/random/boot_id")).trim().equals(boot),"boot changed");
        ManagedGpuPriorityIntent value=ManagedGpuPriorityIntent.parse(read(root.resolve("managed.v1")));
        OwnedGpuPriorityLease.Desired requested=value.desiredFor(boot,session);
        ManagedGpuPriorityIntent prior=seen.get(value.revision);
        require(prior==null || (prior.operation.equals(value.operation) &&
                prior.desiredFor(boot,session).same(requested)),"operation revision collision");
        seen.put(value.revision,value);
        while(seen.size()>32) seen.remove(seen.keySet().iterator().next());
        latest=value;
        return requested;
    }

    private static void atomic(Path destination, String text) throws Exception {
        require(!Files.isSymbolicLink(destination),"symbolic result path");
        Path temporary=Files.createTempFile(destination.getParent(),".gpu-write-",".tmp");
        try {
            try(FileOutputStream out=new FileOutputStream(temporary.toFile())) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            Files.move(temporary,destination,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private String identity(String phase) {
        String text="schema=1\nboot="+boot+"\nsession="+session+"\npid="+pid+
                "\nbirth="+birth+"\nphase="+phase+"\n";
        if(binding!=null) text+="service_pid="+binding.servicePid+"\nservice_birth="+binding.serviceBirth+
                "\nartifact_binding="+binding.artifactBinding+"\n";
        return text;
    }

    private void owner(String phase) throws Exception {
        atomic(sessionRoot.resolve("owner.v1"),identity(phase));
    }

    private void publish(OwnedGpuPriorityLease.Result result, String phase, String cleanup) throws Exception {
        String body=identity(phase)+"status="+result.status+"\nrevision="+result.revision+
                "\nobserved_ms="+result.observedAtMs+"\npossible_until_ms="+result.leaseMayRemainUntilMs+
                "\ncleanup="+cleanup+"\n";
        if(result.observation!=null) {
            OwnedGpuPriorityLease.Row own=result.observation.own;
            body+="effective_max_khz="+result.observation.effectiveMaxKhz+
                    "\nown_present="+(own==null?0:1)+"\n";
            if(own!=null) body+="token="+own.token+"\nacquisition="+own.acquisition+
                    "\nlease_ms="+own.leaseMs+"\n";
        }
        ManagedGpuPriorityIntent intent=seen.get(result.revision);
        if(intent!=null) body+="operation="+intent.operation+"\nenabled="+(intent.enabled?1:0)+
                "\nmax_khz="+intent.ceilingKhz+"\n";
        atomic(sessionRoot.resolve("status.v1"),body);
        if(intent!=null && result.canAcknowledge()) {
            Path resultFile=sessionRoot.resolve("results").resolve(intent.revision+"."+intent.operation);
            if(!Files.exists(resultFile,LinkOption.NOFOLLOW_LINKS)) atomic(resultFile,body);
        }
    }

    private void stopped(OwnedGpuPriorityLease.Result result, OwnedGpuPriorityLease.Result cleanup)
            throws Exception {
        publish(result,"STOPPED",cleanup.status.toString());
        atomic(sessionRoot.resolve("cleanup.v1"),identity("STOPPED")+"status="+cleanup.status+
                "\nobserved_ms="+cleanup.observedAtMs+"\nown_present="+
                (cleanup.observation==null?-1:cleanup.observation.own==null?0:1)+"\n");
        owner("STOPPED");
    }

    @SuppressWarnings("deprecation")
    private void watch() {
        observer=new FileObserver(root.toString(),FileObserver.MOVED_TO|FileObserver.CLOSE_WRITE|
                FileObserver.DELETE_SELF|FileObserver.MOVE_SELF) {
            @Override public void onEvent(int event,String path) {
                if(path==null || path.equals("managed.v1")) {
                    if(changed.availablePermits()==0) changed.release();
                }
            }
        };
        observer.startWatching();
    }

    private boolean finishOff(OwnedGpuPriorityLease core, OwnedGpuPriorityLease.Result result,
                              FileLock workerLock) throws Exception {
        try (PerformanceControllerLock lock = PerformanceControllerLock.acquire(root)) {
            if (lock == null) return false;
            OwnedGpuPriorityLease.Desired now=desired();
            if(now.revision!=result.revision || now.enabled) return false;
            OwnedGpuPriorityLease.Result cleanup=core.close();
            stopped(cleanup,cleanup);
            workerLock.release();
            return true;
        }
    }

    private void run() throws Exception {
        Path lockPath=root.resolve("gpu-session.lock");
        require(!Files.isSymbolicLink(lockPath),"symbolic worker lock");
        try(FileChannel channel=FileChannel.open(lockPath,StandardOpenOption.CREATE,StandardOpenOption.WRITE);
            FileLock workerLock=channel.tryLock()) {
            require(workerLock!=null,"another GPU session owns the module");
            require(Files.isDirectory(sessionRoot.resolve("results"),LinkOption.NOFOLLOW_LINKS),
                    "prepared result directory required");
            owner("STARTING");
            watch();
            OwnedGpuPriorityLease core=null;
            HyPerGpuPriorityBackend backend=null;
            try {
                backend=HyPerGpuPriorityBackend.open(this::desired);
                binding=backend.identity();
                core=new OwnedGpuPriorityLease(backend);
                owner("RUNNING");
                while(true) {
                    OwnedGpuPriorityLease.Result result=core.step();
                    if(result.status!=OwnedGpuPriorityLease.Status.ACTIVE_CACHED)
                        publish(result,"RUNNING","not_requested");
                    if(result.status==OwnedGpuPriorityLease.Status.OFF) {
                        if(finishOff(core,result,workerLock)) return;
                    } else if(result.status!=OwnedGpuPriorityLease.Status.ACTIVE &&
                            result.status!=OwnedGpuPriorityLease.Status.ACTIVE_CACHED &&
                            result.status!=OwnedGpuPriorityLease.Status.OBSERVATION_PENDING &&
                            result.status!=OwnedGpuPriorityLease.Status.SUPERSEDED) {
                        OwnedGpuPriorityLease.Result cleanup=core.close();
                        stopped(result,cleanup);
                        return;
                    }
                    if(result.status!=OwnedGpuPriorityLease.Status.SUPERSEDED) {
                        changed.tryAcquire(1000,TimeUnit.MILLISECONDS);
                        changed.drainPermits();
                    }
                }
            } catch(Exception failure) {
                if(core!=null) {
                    OwnedGpuPriorityLease.Result cleanup=core.close();
                    stopped(cleanup,cleanup);
                }
                owner("STOPPED");
                throw failure;
            } finally {
                if(backend!=null) backend.close();
                if(observer!=null) observer.stopWatching();
            }
        }
    }

    private void verifyRecovery() throws Exception {
        Path lockPath=root.resolve("gpu-session.lock");
        require(!Files.isSymbolicLink(lockPath),"symbolic worker lock");
        try(FileChannel channel=FileChannel.open(lockPath,StandardOpenOption.CREATE,StandardOpenOption.WRITE);
            FileLock workerLock=channel.tryLock()) {
            require(workerLock!=null,"previous GPU session still owns the module");
            Path owner=sessionRoot.resolve("owner.v1");
            if(Files.notExists(owner)) owner=sessionRoot.resolve("launch.v1");
            require(!Files.isSymbolicLink(owner),"symbolic previous owner");
            Map<String,String> values=new LinkedHashMap<>();
            for(String line:read(owner).split("\n")) {
                int equals=line.indexOf('=');
                require(equals>0 && values.put(line.substring(0,equals),line.substring(equals+1))==null,
                        "previous owner field");
            }
            require("1".equals(values.get("schema")) && boot.equals(values.get("boot")) &&
                    session.equals(values.get("session")),"previous owner generation");
            int priorPid=Integer.parseInt(values.get("pid"));
            long priorBirth=Long.parseLong(values.get("birth"));
            OwnedGpuPriorityLease.Desired before=desired();
            try(HyPerGpuPriorityBackend backend=HyPerGpuPriorityBackend.open(this::desired)) {
                long observed=backend.verifyExitedSessionAbsent(priorPid,priorBirth);
                require(before.same(desired()),"intent changed during recovery proof");
                OwnedGpuPriorityLease.Identity service=backend.identity();
                System.out.println("schema=1\nboot="+boot+"\nsession="+session+"\npid="+priorPid+
                        "\nbirth="+priorBirth+"\nstatus=OFF\nown_present=0\nobserved_ms="+observed+
                        "\nservice_pid="+service.servicePid+"\nservice_birth="+service.serviceBirth+
                        "\nartifact_binding="+service.artifactBinding);
            }
        }
    }

    public static void main(String[] args) {
        try {
            if(args.length==4 && args[0].equals("recover")) {
                new ManagedGpuPriorityWorker(Paths.get(args[1]),args[2],args[3]).verifyRecovery();
                System.exit(0);
            }
            if(args.length==1 && args[0].equals("capabilities")) {
                try(HyPerGpuPriorityBackend backend=HyPerGpuPriorityBackend.open(
                        () -> new OwnedGpuPriorityLease.Desired(0,false,0))) {
                    System.out.println("{\"schema\":1,\"available\":true,\"boot\":\""+
                            backend.identity().boot+"\",\"ceilings_khz\":"+
                            java.util.Arrays.toString(backend.supportedCeilingsKhz())+"}");
                }
                System.exit(0);
            }
            if(args.length==2 && args[0].equals("check")) {
                int target=Integer.parseInt(args[1]);
                try(HyPerGpuPriorityBackend backend=HyPerGpuPriorityBackend.open(
                        () -> new OwnedGpuPriorityLease.Desired(0,false,0))) {
                    require(backend.supportsExactCeiling(target),"unsupported exact GPU ceiling");
                    System.out.println("qualified");
                }
                System.exit(0);
            }
            require(args.length==3,"state directory, boot and session required");
            new ManagedGpuPriorityWorker(Paths.get(args[0]),args[1],args[2]).run();
            System.exit(0);
        } catch(Exception error) {
            System.err.println("GPU worker stopped: "+error.getClass().getSimpleName());
            System.exit(2);
        }
    }
}
