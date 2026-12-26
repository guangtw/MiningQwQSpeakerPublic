package com.example.block;

import net.minecraft.util.StringIdentifiable;

/** Horizontal socket mask is ordered north, south, east, west (low to high). */
public enum ScaffoldShape implements StringIdentifiable {
    VERTICAL("vertical"),
    NS("ns"),
    EW("ew"),
    NE("ne"),
    NW("nw"),
    SE("se"),
    SW("sw"),
    NSE("nse"), NSW("nsw"), NEW("new"), SEW("sew"), NSEW("nsew"),
    JOINT_N("joint_n"), JOINT_S("joint_s"), JOINT_E("joint_e"), JOINT_W("joint_w"),
    JOINT_NS("joint_ns"), JOINT_EW("joint_ew");

    private static final ScaffoldShape[] JOINTS = {
            VERTICAL, JOINT_N, JOINT_S, JOINT_NS, JOINT_E, NE, SE, NSE,
            JOINT_W, NW, SW, NSW, JOINT_EW, NEW, SEW, NSEW
    };

    public static ScaffoldShape resolve(boolean n, boolean s, boolean e, boolean w, boolean up, boolean down) {
        if (!up && !down) {
            if ((n || s) && !e && !w) return NS;
            if ((e || w) && !n && !s) return EW;
        }
        return JOINTS[(n ? 1 : 0) | (s ? 2 : 0) | (e ? 4 : 0) | (w ? 8 : 0)];
    }

    String sockets() {
        return id.substring(id.lastIndexOf('_') + 1);
    }

    private final String id;

    ScaffoldShape(String id) {
        this.id = id;
    }

    @Override
    public String asString() {
        return id;
    }
}
