package com.example.stagelink;

import org.lwjgl.stb.STBVorbisInfo;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;

import static org.lwjgl.stb.STBVorbis.*;

/** Streaming Ogg Vorbis adapter for the STB runtime shipped with the game. */
final class VorbisInput extends InputStream {
    private final int channels;
    private final short[] pcm = new short[8192];
    private long decoder;
    private int offset, end;

    private VorbisInput(long decoder, int channels) {
        this.decoder = decoder;
        this.channels = channels;
    }

    static AudioInputStream open(File file) throws IOException {
        long decoder = stb_vorbis_open_filename(file.getAbsolutePath(), new int[1], null);
        if (decoder == 0) throw new IOException("无法读取 Ogg Vorbis");
        try (var info = STBVorbisInfo.malloc()) {
            stb_vorbis_get_info(decoder, info);
            int channels = info.channels();
            int rate = info.sample_rate();
            if (channels < 1 || channels > 2 || rate < 8000 || rate > 192000)
                throw new IOException("不支持的 Vorbis 声道或采样率");
            return new AudioInputStream(new VorbisInput(decoder,channels),
                    new AudioFormat(rate,16,channels,true,false),AudioSystem.NOT_SPECIFIED);
        } catch (Throwable error) {
            stb_vorbis_close(decoder);
            throw error;
        }
    }

    @Override public synchronized int read() throws IOException {
        if (decoder == 0) throw new IOException("closed");
        if (end == offset) {
            end = 2*channels*stb_vorbis_get_samples_short_interleaved(decoder,channels,pcm);
            offset = 0;
            if (end == 0) return -1;
        }
        int index = offset++;
        return (pcm[index/2] >>> (8*(index&1))) & 255;
    }

    @Override public synchronized int read(byte[] bytes,int start,int length) throws IOException {
        java.util.Objects.checkFromIndexSize(start,length,bytes.length);
        if (length == 0) return 0;
        int first = read();
        if (first == -1) return -1;
        bytes[start] = (byte)first;
        int count = Math.min(length-1,end-offset);
        for (int i=0;i<count;i++) {
            int index = offset++;
            bytes[start+1+i] = (byte)(pcm[index/2] >>> (8*(index&1)));
        }
        return count+1;
    }

    @Override public synchronized void close() {
        if (decoder != 0) stb_vorbis_close(decoder);
        decoder = 0;
    }
}