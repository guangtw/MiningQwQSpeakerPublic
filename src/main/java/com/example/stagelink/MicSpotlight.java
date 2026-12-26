package com.example.stagelink;

/** One decision per stage, every 250 ms. Ignore single peaks from another microphone. */
final class MicSpotlight {
    private int performer=-1, challenger=-1, consecutive, quiet;

    int choose(int loudest, int peak, int current) {
        if (peak<3) {
            challenger=-1;
            consecutive=0;
            if (++quiet>=4) performer=-1;
            return performer;
        }
        quiet=0;
        if (performer<0) performer=loudest;
        if (performer==loudest || peak<current*1.32+2) {
            challenger=-1;
            consecutive=0;
        } else {
            if (challenger!=loudest) { challenger=loudest;consecutive=0; }
            if (++consecutive>=2) {
                performer=loudest;
                challenger=-1;
                consecutive=0;
            }
        }
        return performer;
    }

    int performer() { return performer; }
}
