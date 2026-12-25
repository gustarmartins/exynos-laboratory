package com.mekki.exynos2200.worker;

import java.util.HashMap;
import java.util.Map;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

public final class ManagedFrequencyPriorityActivation {
    private static final String UUID="[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    public final HyPerClockResource resource;
    public final String boot,session,workerSession,operation;
    public final long revision;

    private ManagedFrequencyPriorityActivation(Map<String,String> values) {
        require(values.size()==7 && "1".equals(values.get("schema")),"activation schema");
        String kind=values.get("resource");
        require("gpu".equals(kind) || "cpu_ufc".equals(kind) || "little_headroom".equals(kind),"activation resource");
        resource=ManagedFrequencyPriorityRecovery.resource(kind);
        boot=values.get("boot");session=values.get("session");workerSession=values.get("worker_session");
        require(boot!=null && session!=null && workerSession!=null && boot.matches(UUID) &&
                session.matches(UUID) && workerSession.matches(UUID),"activation identity");
        operation=values.get("operation");
        require(operation!=null && operation.matches("[A-Za-z0-9_-]{1,96}"),"activation operation");
        String number=values.get("revision");
        require(number!=null && number.matches("[1-9][0-9]*"),"activation revision");
        revision=Long.parseLong(number);
    }

    public static ManagedFrequencyPriorityActivation parse(String document) {
        require(document!=null && document.length()<=2048 && document.indexOf('\0')<0 &&
                document.indexOf('\r')<0 && document.indexOf('\uFFFD')<0,"activation encoding");
        Map<String,String> values=new HashMap<>();
        for(String line:document.split("\n",-1)) {
            if(line.isEmpty())continue;
            int equal=line.indexOf('=');
            require(equal>0 && equal==line.lastIndexOf('='),"activation field encoding");
            String key=line.substring(0,equal);
            require(key.matches("schema|resource|boot|session|worker_session|revision|operation"),"activation field");
            require(values.put(key,line.substring(equal+1))==null,"duplicate activation field");
        }
        return new ManagedFrequencyPriorityActivation(values);
    }

    public void requireMatches(HyPerClockResource expected,String expectedBoot,String expectedWorker,
                               ManagedFrequencyPriorityIntent intent) {
        require(resource==expected && intent.resource==expected && boot.equals(expectedBoot) &&
                workerSession.equals(expectedWorker) && intent.boot.equals(boot) &&
                intent.session.equals(session),"activation dispatch identity");
        require(intent.revision>=revision && (intent.revision!=revision ||
                intent.operation.equals(operation)),"activation dispatch revision");
    }
}
