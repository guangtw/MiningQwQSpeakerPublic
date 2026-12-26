package com.example.audio.soundfield.propagation;

import java.util.List;

/** Energy decay over the ordered ray segments emitted by ListenerPathTracer. */
final class TracedDecay {
    private TracedDecay() {}

    static RoomEstimate measure(List<HitPoint> hits, int launched, int bounces, int horizon, boolean water) {
        var room = new RoomEstimate();
        int first = 0, returns = 0, opportunities = 0, continued = 0;
        boolean tested = false;
        double censoredEnergy = 0;
        int secondHits = 0;
        double early = 0, secondary = 0, interWall = 0, reflected = 0;
        double roughness = 0, treble = 0, trebleWeight = 0, energy = 1, secondaryDistance = 0;
        double speed = water ? 1500.0 : 340.0;
        double firstDistance = 0;
        for (var hit : hits) if (hit.round == 0) {
            first++;
            firstDistance += hit.distance;
        }
        double radius = firstDistance / Math.max(1, first);
        for (var hit : hits) {
            if (hit.round == 0) energy = 1;
            else if (tested) continued++;
            else if (hit.round == 1) censoredEnergy -= energy;
            double retention = 1.0 - hit.material.absorption();
            energy *= retention;
            reflected += retention;
            roughness += hit.material.roughness();
            // A ray cut short by the tracing budget is not evidence of an opening.
            tested = hit.round + 1 < bounces && horizon - hit.journey >= 2.0 * radius;
            if (tested) opportunities++;
            if (hit.round == 0) {
                early += energy;
                if (!tested) censoredEnergy += energy;
                int i = hit.face.ordinal();
                room.wallEnergy[i] += (float)energy;
                room.wallDelaySec[i] += (float)(energy * hit.distance * 2.0 / speed);
            } else {
                returns++;
                interWall += hit.distance;
                if (hit.round == 1) {
                    // Compare the same path order across quality levels. Later hits estimate
                    // loop losses and must not darken the initial diffuse arrivals a second time.
                    treble += hit.trebleSurvival * energy;
                    trebleWeight += energy;
                    secondHits++;
                    secondary += energy;
                    secondaryDistance += hit.journey * energy;
                }
            }
        }
        for (int i=0; i<room.wallEnergy.length; i++) {
            if (room.wallEnergy[i] > 0) room.wallDelaySec[i] /= room.wallEnergy[i];
            room.wallEnergy[i] /= launched;
        }
        double coverage = first / (double)launched;
        double albedo = reflected / Math.max(1, hits.size());
        double chord = returns == 0 ? radius * 2 : interWall / returns;
        double bounceCoverage = opportunities > 0 ? (double)continued / opportunities : coverage;
        // Remaining energy after one collision, including escape through open solid angles.
        double survival = Math.clamp(albedo * Math.sqrt(coverage * bounceCoverage), 1e-6, 0.999);
        // E(t) = E0 * survival^(ct / chord). 60 dB is a millionfold loss of energy.
        double rt = -Math.log(1e6) * chord / (speed * Math.log(survival));
        room.rt60 = (float)Math.clamp(rt, 0.15, 6.8);
        room.meanFreePath = (float)chord;
        room.openSpace = (float)(1.0 - coverage);
        room.hitDensity = (float)(coverage * bounceCoverage);
        room.diffusion = (float)(roughness / Math.max(1, hits.size()));
        room.density = (float)(survival * coverage);
        room.earlyRefGain = (float)Math.sqrt(early / launched);
        room.earlyRefDelaySec = (float)(2.0 * radius / speed);
        double secondEnergy = secondary / launched;
        // Beyond the budget, extrapolate only from actual second hits. Never fabricate a
        // late field from a single isolated surface, even when that surface is very far away.
        if (secondHits > 0 && censoredEnergy > 0) {
            secondEnergy += censoredEnergy * bounceCoverage * albedo / launched;
            secondEnergy = Math.min(early / launched, secondEnergy);
        }
        room.lateRefGain = (float)Math.sqrt(secondEnergy);
        room.lateRefDelaySec = (float)((secondary > 0 ? secondaryDistance / secondary : radius + chord) / speed);
        room.lateTrebleSurvival = trebleWeight > 0 ? (float)(treble / trebleWeight) : 0;
        room.hfGain = (float)(Math.sqrt(room.lateTrebleSurvival) * (water ? 0.15 : 1.0));
        room.echoTime = room.earlyRefDelaySec;
        room.echoDepth = 0;
        room.valid = room.tracedEnergy = true;
        room.updatedAtMs = System.currentTimeMillis();
        return room;
    }
}
