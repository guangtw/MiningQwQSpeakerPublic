package com.example.stagelink;

import javax.sound.sampled.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Input is opened only for a locally keyed, server-granted channel. */
class MicInput {
    static final AudioFormat FORMAT=new AudioFormat(48000,16,1,true,false);
    private static final DataLine.Info LINE=new DataLine.Info(TargetDataLine.class,FORMAT);
    private volatile List<Mixer.Info> devices=List.of();
    private volatile int device;
    volatile int gain=100, gate=45, level, cleanup;
    volatile boolean live;
    private int peak;

    synchronized int meter() {
        int value=Math.max(peak,level);
        peak=0;
        return value;
    }
    volatile String failure;
    private volatile int generation;
    private volatile long lastKey;
    void renew() { lastKey=System.nanoTime(); }
    private volatile InputStream stream;
    private SpeakerEcho reference;
    private boolean enumerated;

    String deviceName() {
        if(!enumerated) {
            enumerated=true;
            Thread.startVirtualThread(()->{
                var found=new ArrayList<Mixer.Info>();
                for(var info:AudioSystem.getMixerInfo()) {
                    try { if(AudioSystem.getMixer(info).isLineSupported(LINE)) found.add(info); }
                    catch(RuntimeException ignored) {}
                }
                devices=List.copyOf(found);
            });
        }
        return device==0 ? "系统默认输入" : devices.get(device-1).getName();
    }

    void next() { if(!live) device=(device+1)%(devices.size()+1); }

    InputStream open() throws Exception {
        int selected=device;
        var line=(TargetDataLine)(selected==0 ? AudioSystem.getLine(LINE) :
                AudioSystem.getMixer(devices.get(selected-1)).getLine(LINE));
        try {
            line.open(FORMAT,7680);
            line.start();
            return new AudioInputStream(line);
        } catch(Exception err) { line.close(); throw err; }
    }

    // Releasing the key must interrupt a blocked read off the UI thread.
    // The reader also owns a try-with-resources close when it exits. Give
    // exactly one of the two workers ownership of the native device.
    private static final class Capture extends FilterInputStream {
        private final AtomicBoolean released=new AtomicBoolean();

        Capture(InputStream input) { super(input); }

        @Override public void close() throws IOException {
            if (released.compareAndSet(false,true)) super.close();
        }
    }

    synchronized void start(Consumer<byte[]> publish) {
        if(live) return;
        int id=++generation;
        live=true;
        failure=null;
        Thread.ofPlatform().daemon().name("StageLink microphone").start(()->{
            var denoise=cleanup==0 ? null : new VoiceDenoiser();
            var echo=cleanup==2 ? new SpeakerEcho() : null;
            try(var in=new Capture(open()); echo) {
                synchronized(this) {
                    if(id!=generation) return;
                    stream=in;
                    reference=echo;
                    if (echo!=null) echo.start();
                }
                var strip=new Strip();
                while(generation==id) {
                    var frame=in.readNBytes(1920);
                    if(frame.length!=1920) throw new EOFException();
                    if(System.nanoTime()-lastKey>900_000_000L) throw new IOException("inactive");
                    if (echo!=null) echo.process(frame);
                    if (denoise!=null) denoise.process(frame);
                    int meter=strip.process(frame,gain,gate);
                    synchronized(this) {
                        if(generation!=id) return;
                        peak=Math.max(peak,meter);
                        level=meter;
                        publish.accept(frame);
                    }
                }
            } catch(Exception | LinkageError e) {
                synchronized(this) {
                    if(generation==id) {
                        failure="输入不可用，检查权限或切换 48 kHz 设备";
                        peak=level=0;
                        live=false;
                        stream=null;
                        reference=null;
                    }
                }
            }
        });
    }

    synchronized void stop() {
        ++generation;
        live=false;
        peak=level=0;
        if (reference!=null) {reference.close();reference=null;}
        var old=stream;
        stream=null;
        if(old!=null) Thread.startVirtualThread(()->{try {old.close();} catch(IOException ignored) {}});
    }

    // 85 Hz DC/handling-noise filter, held gate and a soft peak knee.
    static final class Strip {
        private double previous,high,envelope,open;
        private int hold;
        int process(byte[] data,int gain,int gate) {
            double threshold=gate==0 ? 0 : Math.pow(10,-gate/20.0);
            double peak=0;
            for(int i=0;i<data.length;i+=2) {
                double raw=((data[i+1]<<8)|(data[i]&255))/32768.0;
                high=.989*(high+raw-previous);
                previous=raw;
                double sample=high*gain/100;
                envelope=Math.max(Math.abs(sample),envelope*.9994);
                if(envelope>=threshold) hold=5760;
                if(hold>0) { hold--; open+=(1-open)*.006; }
                else open*=.9996;
                double x=sample*open;
                if(Math.abs(x)>.62) x=Math.copySign(.62+.32*Math.tanh((Math.abs(x)-.62)/.32),x);
                peak=Math.max(peak,Math.abs(x));
                int v=(int)Math.round(32767*x);
                data[i]=(byte)v;
                data[i+1]=(byte)(v>>8);
            }
            return (int)Math.round(100*peak);
        }
    }
}
