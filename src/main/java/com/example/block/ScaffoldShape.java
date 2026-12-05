package com.example.block;

import net.minecraft.util.StringIdentifiable;

/**
 * Rail-like truss shape for a single 1×1×1 scaffold cell.
 * <ul>
 *   <li>{@link #VERTICAL} — isolated or pure vertical stack</li>
 *   <li>{@link #NS}/{@link #EW} — straight horizontal runs</li>
 *   <li>{@link #NE}/{@link #NW}/{@link #SE}/{@link #SW} — horizontal corners</li>
 * </ul>
 */
public enum ScaffoldShape implements StringIdentifiable {
    VERTICAL("vertical"),
    NS("ns"),
    EW("ew"),
    NE("ne"),
    NW("nw"),
    SE("se"),
    SW("sw");

    private final String id;

    ScaffoldShape(String id) {
        this.id = id;
    }

    @Override
    public String asString() {
        return id;
    }
}
