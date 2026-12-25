package com.mekki.exynos2200.worker;

import java.util.HashMap;
import java.util.Map;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

public final class ManagedFrequencyPriorityIntent {
    private static final String UUID="[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    public final HyPerClockResource resource;
    public final String boot,session,operation;
    public final long revision;
    public final boolean enabled;
    public final int ceilingKhz;

    private ManagedFrequencyPriorityIntent(HyPerClockResource resource,Map<String,String> fields) {
        this.resource=java.util.Objects.requireNonNull(resource);
        String prefix=prefix(resource);
        require(fields.size()==8 && "1".equals(fields.get(prefix+"SCHEMA")),"priority intent schema");
        boot=fields.get(prefix+"BOOT");session=fields.get(prefix+"SESSION");
        operation=fields.get(prefix+"OPERATION");
        require(boot!=null && session!=null && boot.matches(UUID) && session.matches(UUID),"priority identity");
        require(operation!=null && operation.matches("[A-Za-z0-9_-]{1,96}"),"priority operation");
        revision=number(fields.get(prefix+"REVISION"));
        require(revision>0 && revision<=number(fields.get("REVISION")),"priority revision");
        String on=fields.get(prefix+"ENABLED");
        require("0".equals(on) || "1".equals(on),"priority enabled");
        enabled="1".equals(on);
        long ceiling=number(fields.get(prefix+"MAX_KHZ"));
        require(ceiling<=Integer.MAX_VALUE && (!enabled || ceiling>0),"priority exact ceiling");
        ceilingKhz=(int)ceiling;
    }

    static String prefix(HyPerClockResource resource) {
        java.util.Objects.requireNonNull(resource);
        return resource.intentPrefix;
    }

    private static long number(String value) {
        require(value!=null && value.matches("0|[1-9][0-9]*"),"priority number encoding");
        return Long.parseLong(value);
    }

    public static ManagedFrequencyPriorityIntent parse(String document,HyPerClockResource resource) {
        String prefix=prefix(resource);
        require(document!=null && document.length()<=65536 && document.indexOf('\0')<0 &&
                document.indexOf('\r')<0 && document.indexOf('\uFFFD')<0,"managed intent encoding");
        Map<String,String> fields=new HashMap<>();
        for(String line:document.split("\n",-1)) {
            if(line.startsWith(prefix) || line.startsWith("REVISION=")) {
                int equal=line.indexOf('=');
                require(equal>0 && equal==line.lastIndexOf('='),"priority field encoding");
                String key=line.substring(0,equal),value=line.substring(equal+1);
                require(key.equals("REVISION") || key.matches(prefix+
                        "(SCHEMA|BOOT|SESSION|OPERATION|REVISION|ENABLED|MAX_KHZ)"),"unknown priority field");
                require(fields.put(key,value)==null,"duplicate priority field");
            }
        }
        return new ManagedFrequencyPriorityIntent(resource,fields);
    }

    public OwnedFrequencyPriorityLease.Desired desiredFor(String expectedBoot,String expectedSession) {
        require(boot.equals(expectedBoot) && session.equals(expectedSession),"priority session changed");
        return new OwnedFrequencyPriorityLease.Desired(revision,enabled,ceilingKhz);
    }
}
