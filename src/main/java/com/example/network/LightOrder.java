package com.example.network;

import com.example.network.StageRigPacket.Lamp;
import com.example.block.LightCue;
import net.minecraft.util.math.BlockPos;
import java.util.*;

/** A sequence is a permutation of groups, then a local order within each group. */
public final class LightOrder {
    private LightOrder() {}

    private static List<Integer> decode(int permutation) {
        var order=new ArrayList<Integer>();
        for (int i=0;i<4;i++) order.add(1+((permutation>>(i*2))&3));
        return order;
    }

    public static int encode(List<Integer> groups) {
        int packed=0;
        for (int i=0;i<4;i++) packed|=(groups.get(i)-1)<<(2*i);
        return packed;
    }

    public static List<Integer> groups(List<Lamp> lamps) {
        var counts=new TreeMap<Integer,Integer>();
        for (var l:lamps) counts.merge(l.cue().permutation(),1,Integer::sum);
        int stored=counts.entrySet().stream().max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey).orElse(228);
        var order=decode(stored);
        return new HashSet<>(order).size()==4 ? order : decode(228);
    }

    /** Starting from the north-west corner, minimize cable travel across irregular rigs. */
    private static void nearest(List<Lamp> list, Comparator<Lamp> tie) {
        list.sort(tie);
        for (int i=1;i<list.size();i++) {
            BlockPos previous=list.get(i-1).pos();
            int best=i;
            for (int j=i+1;j<list.size();j++) {
                double a=previous.getSquaredDistance(list.get(j).pos());
                double b=previous.getSquaredDistance(list.get(best).pos());
                if (a<b || (a==b && tie.compare(list.get(j),list.get(best))<0)) best=j;
            }
            Collections.swap(list,i,best);
        }
    }

    /** Sort group centres along the long axis of the rig. Keep empty slots in their relative order. */
    public static List<Integer> automaticGroups(List<Lamp> lamps) {
        var order=groups(lamps);
        var x=new IntSummaryStatistics[5];
        var z=new IntSummaryStatistics[5];
        for (int i=0;i<=4;i++) {
            x[i]=new IntSummaryStatistics();
            z[i]=new IntSummaryStatistics();
        }
        for (var l:lamps) {
            x[l.cue().group()].accept(l.pos().getX());
            z[l.cue().group()].accept(l.pos().getZ());
        }
        var xs=new DoubleSummaryStatistics();
        var zs=new DoubleSummaryStatistics();
        for (int i:order) if (x[i].getCount()>0) {
            xs.accept(x[i].getAverage());
            zs.accept(z[i].getAverage());
        }
        boolean horizontal=xs.getMax()-xs.getMin()>=zs.getMax()-zs.getMin();
        var major=horizontal ? x : z;
        var minor=horizontal ? z : x;
        order.sort(Comparator.comparingDouble((Integer i)->major[i].getCount()==0
                ? Double.POSITIVE_INFINITY : major[i].getAverage()).thenComparingDouble(i->minor[i].getAverage()));
        return order;
    }

    public static List<Lamp> members(List<Lamp> lamps, int group) {
        return lamps.stream().filter(l -> l.cue().group()==group)
                .sorted(Comparator.comparingInt(l -> l.cue().rank())).toList();
    }

    public static List<Lamp> preset(List<Lamp> lamps, LampEditPacket edit) {
        var sorted=new ArrayList<>(lamps.stream().filter(l->edit.targets().contains(l.pos())).toList());
        if (sorted.isEmpty()) return lamps;
        var x=sorted.stream().mapToInt(l->l.pos().getX()).summaryStatistics();
        var z=sorted.stream().mapToInt(l->l.pos().getZ()).summaryStatistics();
        boolean wide=x.getMax()-x.getMin()>=z.getMax()-z.getMin();
        sorted.sort(Comparator.comparingInt((Lamp l)->wide ? l.pos().getX() : l.pos().getZ())
                .thenComparingInt(l->wide ? l.pos().getZ() : l.pos().getX()).thenComparingInt(l->l.pos().getY()));
        for(int i=0;i<sorted.size();i++) {
            var l=sorted.get(i);
            var cue=l.cue().preset(edit.value(),i*2<sorted.size() ? 1 : 2);
            sorted.set(i,new Lamp(l.pos(),true,l.facing(),cue,l.pitch()));
        }
        var result=arrange(sorted,edit);
        for(var l:lamps) if(!edit.targets().contains(l.pos())) result.add(l);
        return result;
    }

    public static List<Lamp> arrange(List<Lamp> lamps, LampEditPacket edit) {
        List<Integer> order=groups(lamps);
        Map<BlockPos,Integer> picks=new HashMap<>();
        for (var pos:edit.targets()) picks.put(pos,picks.size());
        if (edit.edit()==LightCue.Edit.GROUP_ORDER) {
            // Four two-bit group IDs, validated as a permutation.
            List<Integer> requested=decode(edit.value());
            if (new HashSet<>(requested).size()==4) order=requested;
        }
        var result=new ArrayList<Lamp>();
        int beats=(int)lamps.stream().filter(l->l.cue().chasing()).count(), index=0;
        int permutation=encode(order);
        order.add(0);
        for (int g:order) {
            var list=new ArrayList<>(members(lamps,g));
            if (list.isEmpty()) continue;
            var first=list.stream().filter(l->!picks.containsKey(l.pos())).findFirst().orElse(list.getFirst());
            int method=first.cue().ordering();
            boolean targeted=edit.edit()==LightCue.Edit.ORDER && list.stream().anyMatch(l->picks.containsKey(l.pos()));
            if (targeted) method=Math.clamp(edit.value(),0,4);
            double cx=list.stream().mapToInt(l->l.pos().getX()).average().orElse(0);
            double cz=list.stream().mapToInt(l->l.pos().getZ()).average().orElse(0);
            Comparator<Lamp> horizontal=Comparator.comparingInt((Lamp l)->l.pos().getX())
                    .thenComparingInt(l->l.pos().getZ()).thenComparingInt(l->l.pos().getY());
            if (method==4) nearest(list,horizontal);
            else if (method==1) list.sort(Comparator.comparingInt((Lamp l)->l.pos().getZ()).thenComparing(horizontal));
            else if (method==2) list.sort(Comparator.comparingDouble((Lamp l)->Math.hypot(
                    l.pos().getX()-cx,l.pos().getZ()-cz)).thenComparing(horizontal));
            else if (method==0) list.sort(horizontal);
            else if (targeted) list.sort(Comparator.comparingInt(l->picks.getOrDefault(l.pos(),512)));
            for (int i=0;i<list.size();i++) {
                var l=list.get(i);
                result.add(new Lamp(l.pos(),l.lit(),l.facing(),l.cue().ordered(result.size()*512/lamps.size(),permutation,method).beatPosition(l.cue().chasing() ? index++ : 0,beats),l.pitch()));
            }
        }
        return result;
    }
}
