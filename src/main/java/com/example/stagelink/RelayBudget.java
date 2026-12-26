package com.example.stagelink;

import java.util.Properties;

/** Server-wide, rolling 60-minute budgets in MiB. Always opt-in, always finite.
 * Account for both directions and conservatively charge framing even when the link compresses it. */
final class RelayBudget {
    private static final long MINUTE=60_000_000_000L;
    private static final int MAX_MB=4096;
    static final int BLOCK=12*1024;
    static final int OPUS=256;
    private final long[] minutes=new long[61];
    private long minute=Long.MIN_VALUE, used;
    final int hourlyMiB;
    final int songMiB;

    RelayBudget(Properties config,boolean voice) {
        String name=voice ? "Voice" : "Asset";
        boolean on=Boolean.parseBoolean(config.getProperty("allowInBand"+name+"Relay","false"));
        int cap=number(config,voice?"voiceRelayHourlyMb":"assetRelayHourlyMb",0);
        int max=number(config,"assetRelayMaxSongMb",8);
        hourlyMiB=on && cap>0 && cap<=MAX_MB && (voice || max>=1 && max<=8) ? cap : 0;
        songMiB=voice || hourlyMiB==0 ? 0 : max;
    }

    private static int number(Properties p,String name,int fallback) {
        try { return Integer.parseInt(p.getProperty(name,Integer.toString(fallback)).strip()); }
        catch (NumberFormatException bad) { return 0; }
    }

    long available(long now) {
        long slot=Math.floorDiv(now,MINUTE);
        if (minute==Long.MIN_VALUE || slot-minute>=minutes.length) {
            java.util.Arrays.fill(minutes,0);
            minute=slot;
            used=0;
        }
        while (minute<slot) {
            int i=Math.floorMod(++minute,minutes.length);
            used-=minutes[i];
            minutes[i]=0;
        }
        return ((long)hourlyMiB<<20)-used;
    }

    private boolean charge(long bytes,long frames,long now) {
        long total=(bytes+frames*96L)*2;
        if (total>available(now)) return false;
        used+=total;
        minutes[Math.floorMod(minute,minutes.length)]+=total;
        return true;
    }

    boolean song(long size,long now) {
        return size>=16 && size<=((long)songMiB<<20) && charge(size,(size+BLOCK-1)/BLOCK,now);
    }

    boolean frame(int size,long now) {
        return size>0 && size<=OPUS && charge(size,1,now);
    }
}
