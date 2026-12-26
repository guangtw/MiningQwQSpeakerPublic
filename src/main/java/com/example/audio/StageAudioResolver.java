package com.example.audio;

import com.example.util.MediaReferences;
import net.minecraft.util.math.BlockPos;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 舞台屏幕 URL 智能解析：
 *
 * 同步阶段：扩展直链正则到 mp3/wav/ogg/flac/aac/m4a/wma/m3u8/mpd 命中即直接给出 audioUrl。
 *
 * 异步阶段：buildProbeScript 给 RinkuBrowser 注入 JS 探针，扫描页面 audio/video/source 的 src，
 *           把媒体 URL、视频矩形、播放时钟、页面 URL 以标记追加到 document.title（//__MQ__| 等）；
 *           标记签名变化时同时 console.info 一次，便于 CEF 显示回调触发。
 *           客户端 ScreenMediaProbeClient 从 CefDisplayHandler 的 onTitleChange/onConsoleMessage
 *           读取标记：媒体 URL 变化时经 ScreenMediaDiscoveredPacket 自动上行服务器；
 *           视频矩形只用于本机巨幕 UV 裁切。
 */
public final class StageAudioResolver {

    private static final String MEDIA_MARKER = "//__MQ__|";
    private static final String VIDEO_MARKER = "//__MQV__|";
    private static final String CLOCK_MARKER = "//__MQC__|";
    private static final String PAGE_MARKER = "//__MQP__|";
    private static final float MIN_VIDEO_SPAN = 0.01f;

    /**
     * 浏览器画布中用于世界屏幕投影的视频矩形，坐标均为从左上角起算的归一化 UV。
     * detected=false 表示尚未找到可信的视频元素，渲染端应回退为整张浏览器纹理。
     */
    public record MediaClock(float positionSec, boolean playing, boolean detected) {
        public static MediaClock idle() {
            return new MediaClock(0.0f, false, false);
        }
    }

    public record VideoCrop(float u0, float v0, float u1, float v1, boolean detected) {
        public static VideoCrop fullFrame() {
            return new VideoCrop(0.0f, 0.0f, 1.0f, 1.0f, false);
        }

        public float width() {
            return u1 - u0;
        }

        public float height() {
            return v1 - v0;
        }
    }

    private static final Pattern DIRECT_AUDIO_URL_PATTERN = Pattern.compile(
            "^https?://.+\\.(mp3|wav|ogg|flac|aac|m4a|wma|m3u8|mpd)(?:[?#].*)?$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern DIRECT_AUDIO_PATH_PATTERN = Pattern.compile(
            "\\.(mp3|wav|ogg|flac|aac|m4a|wma|m3u8|mpd)(?:[?#].*)?$",
            Pattern.CASE_INSENSITIVE);

    private StageAudioResolver() {
    }

    /**
     * 直链快速解析：若 url 本身就是直链音频/流媒体，直接返回；否则返回 null。
     * 不返回 B 站/YouTube 等站点的短效视频 CDN，避免把会员播放地址当成可共享音源。
     */
    public static String tryResolveDirect(String stageScreenUrl) {
        if (stageScreenUrl == null || stageScreenUrl.isBlank()) {
            return null;
        }
        String trimmed = stageScreenUrl.trim();
        if (!MediaReferences.shareable(trimmed)) {
            return null;
        }
        if (DIRECT_AUDIO_URL_PATTERN.matcher(trimmed).matches()) {
            return trimmed;
        }
        return null;
    }

    /**
     * 判断一个候选 URL 是否像音频/流媒体直链。
     */
    public static boolean looksLikeMediaUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        String trimmed = url.trim();
        if (!MediaReferences.automatic(trimmed)) {
            return false;
        }
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            return false;
        }
        return DIRECT_AUDIO_PATH_PATTERN.matcher(trimmed).find();
    }

    /**
     * 会员/登录态绑定的播放器直链：blob、MSE 分片、B 站 upos/bilivideo、YouTube googlevideo。
     * 这些地址不能当舞台网页同步，也不能当下行音源。
     */
    public static boolean isEphemeralVideoCdnUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        String trimmed = url.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("blob:") || lower.startsWith("data:")) {
            return true;
        }
        try {
            return MediaReferences.videoCdn(java.net.URI.create(trimmed));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    /** Match complete delimiters. A bare "__|" also matches JavaScript such as marker__||''. */
    public static String buildProbeScript(BlockPos pos, java.util.UUID session) {
        String suffix = session.toString() + "|";
        return buildProbeScript(pos)
                .replace(MEDIA_MARKER, MEDIA_MARKER + suffix)
                .replace(VIDEO_MARKER, VIDEO_MARKER + suffix)
                .replace(CLOCK_MARKER, CLOCK_MARKER + suffix)
                .replace(PAGE_MARKER, PAGE_MARKER + suffix);
    }

    /**
     * 注入到 RinkuBrowser 的探针脚本：
     * - 扫描页面所有 audio/video/source 的 src，并用 window.__mqProbeBuffer__/__mqProbeSeen__ 去重
     * - hook HTMLMediaElement.src setter 捕获后续注入
     * - 选择视口中面积最大的可见 video，记录其归一化矩形供世界屏幕裁切
     * - 把媒体 URL、视频矩形、播放时钟、页面 URL 写成 document.title 追加标记：
     *   "原标题 //__MQ__|tag|url //__MQV__|tag|u0,v0,u1,v1 //__MQC__|pos|playing //__MQP__|page"
     * - 页面改写标题时，控制台回调只传递矩形和时钟，绝不输出页面和媒体地址
     *
     * 客户端 ScreenMediaProbeClient 通过 onTitleChange/onConsoleMessage 读取标记并自动上行，
     * 无需任何手动"扫描"按钮。无可用 video 时回退为页面 URL 标记。
     */
    public static String buildProbeScript(BlockPos originPos) {
        String tag = originPos != null
                ? originPos.getX() + ":" + originPos.getY() + ":" + originPos.getZ()
                : "0:0:0";
        return "(function(){try{"
                + MediaReferences.PROBE_FILTER
                + "if(!window.__mqProbeBuffer__){window.__mqProbeBuffer__=[];}"
                + "if(!window.__mqProbeSeen__){window.__mqProbeSeen__={};}"
                + "var seen=window.__mqProbeSeen__;var buf=window.__mqProbeBuffer__;"
                + "var clean=function(t){return (t||'').replace(/\\s*\\/\\/__MQ(?:V|C|P)?__\\|.*$/,'');};"
                + "var publish=function(){var t=clean(document.title);"
                + "  if(window.__mqMediaMarker__)t+=window.__mqMediaMarker__;"
                + "  if(window.__mqVideoMarker__)t+=window.__mqVideoMarker__;"
                + "  if(window.__mqClockMarker__)t+=window.__mqClockMarker__;"
                + "  if(window.__mqPageMarker__)t+=window.__mqPageMarker__;"
                + "  if(document.title!==t)document.title=t;"
                + "  var sig=(window.__mqVideoMarker__||'')+(window.__mqClockMarker__||'');"
                + "  if(sig&&window.__mqLastProbeSig__!==sig){window.__mqLastProbeSig__=sig;"
                + "    try{console.info(sig);}catch(e){}}};"
                + "var add=function(u){if(!u)return;if(typeof u!=='string')return;"
                + "  if(u.indexOf('blob:')===0||u.indexOf('data:')===0)return;"
                + "  if(u.indexOf('http')!==0)return;"
                + "  if(/bilivideo\\.|googlevideo\\.|upos-/i.test(u))return;"
                + "  if(seen[u]||!publishable(u)||!publishable(location.href))return;"
                + "  if(buf.length>=64)delete seen[buf.shift()];seen[u]=1;buf.push(u);"
                + "  try{window.__mqMediaMarker__=' //__MQ__|" + tag + "|'+u;publish();}catch(e){}};"
                + "var scanVideo=function(){try{var best=null,bestScore=0;"
                + "  var consider=function(v){try{"
                + "    var r=v.getBoundingClientRect(),s=window.getComputedStyle(v);"
                + "    var visible=r.width>=16&&r.height>=16&&s.display!=='none'&&s.visibility!=='hidden'"
                + "      &&parseFloat(s.opacity||'1')>0&&r.right>0&&r.bottom>0&&r.left<window.innerWidth&&r.top<window.innerHeight;"
                + "    if(!visible)return;var w=Math.min(r.right,window.innerWidth)-Math.max(r.left,0);"
                + "    var h=Math.min(r.bottom,window.innerHeight)-Math.max(r.top,0);var score=w*h*((!v.paused&&v.readyState>=2)?2:1);"
                + "    if(score>bestScore){best=v;bestScore=score;}"
                + "  }catch(e){}};"
                + "  var visit=function(root){if(!root)return;try{root.querySelectorAll('video').forEach(consider);}catch(e){}"
                + "    try{root.querySelectorAll('iframe').forEach(function(f){try{visit(f.contentDocument);}catch(e){}});}catch(e){}};"
                + "  visit(document);"
                + "  if(!best){window.__mqVideoMarker__='';window.__mqClockMarker__='';"
                + "    try{var page=location.href;var c=document.querySelector('link[rel=\"canonical\"]');if(c&&c.href)page=c.href;"
                + "      var og=document.querySelector('meta[property=\"og:url\"]');if(og&&og.content)page=og.content;"
                + "      window.__mqPageMarker__=publishable(page)&&publishable(location.href)?' //__MQP__|'+page:'';}catch(e){window.__mqPageMarker__='';}publish();return;}"
                + "  var r=best.getBoundingClientRect(),vw=Math.max(1,window.innerWidth),vh=Math.max(1,window.innerHeight);"
                + "  var clamp=function(n){return Math.max(0,Math.min(1,n));};"
                + "  var a=[clamp(r.left/vw),clamp(r.top/vh),clamp(r.right/vw),clamp(r.bottom/vh)];"
                + "  if(a[2]-a[0]<0.01||a[3]-a[1]<0.01){window.__mqVideoMarker__='';window.__mqClockMarker__='';publish();return;}"
                + "  window.__mqVideoMarker__=' //__MQV__|" + tag + "|'+a.map(function(n){return n.toFixed(6);}).join(',');"
                + "  try{window.__mqClockMarker__=' //__MQC__|'+(best.currentTime||0).toFixed(3)+'|'+(best.paused?0:1);}catch(e){window.__mqClockMarker__='';}"
                + "  try{var page=location.href;"
                + "    var c=document.querySelector('link[rel=\"canonical\"]'); if(c&&c.href)page=c.href;"
                + "    var og=document.querySelector('meta[property=\"og:url\"]'); if(og&&og.content)page=og.content;"
                + "    window.__mqPageMarker__=publishable(page)&&publishable(location.href)?' //__MQP__|'+page:'';"
                + "  }catch(e){window.__mqPageMarker__='';}"
                + "  publish();"
                + "}catch(e){}};"
                + "var scan=function(){"
                + "  document.querySelectorAll('audio,video,source').forEach(function(el){"
                + "    try{if(el.currentSrc)add(el.currentSrc);if(el.src)add(el.src);}catch(e){}"
                + "  });"
                + "  scanVideo();"
                + "};"
                + "var schedule=function(){if(window.__mqProbeScheduled__)return;window.__mqProbeScheduled__=1;"
                + "  window.requestAnimationFrame(function(){window.__mqProbeScheduled__=0;scan();});};scan();"
                + "if(!window.__mqProbeObs__){window.__mqProbeObs__=new MutationObserver(schedule);"
                + "  window.__mqProbeObs__.observe(document.documentElement||document.body,{childList:true,subtree:true,attributes:true});}"
                + "if(!window.__mqVideoListeners__){window.__mqVideoListeners__=1;"
                + "  ['resize','scroll'].forEach(function(n){window.addEventListener(n,schedule,{passive:true});});"
                + "  ['play','pause','seeked'].forEach(function(n){document.addEventListener(n,schedule,true);});"
                + "  document.addEventListener('fullscreenchange',schedule,{passive:true});}"
                + "try{var sd=Object.getOwnPropertyDescriptor(window.HTMLMediaElement.prototype,'src');"
                + "  if(sd&&sd.set&&!sd.set.__mqWrap__){var orig=sd.set;"
                + "    var wrapped=function(v){try{add(v);}catch(e){}return orig.call(this,v);};"
                + "    wrapped.__mqWrap__=true;sd.set=wrapped;Object.defineProperty(window.HTMLMediaElement.prototype,'src',sd);}"
                + "}catch(e){}"
                + "}catch(e){}})();";
    }

    /**
     * ScreenMediaProbeClient 自动上报路径使用：从浏览器 title 读出 __MQ__ 标记并归一化为单个候选 URL。
     */
    public static String parseDiscoveredFromTitle(String title) {
        if (title == null) {
            return "";
        }
        int idx = title.indexOf(MEDIA_MARKER);
        if (idx < 0) {
            return "";
        }
        String tail = title.substring(idx + MEDIA_MARKER.length());
        int sep = tail.indexOf('|');
        if (sep < 0) {
            return "";
        }
        String urlPart = tail.substring(sep + 1).trim();
        // urlPart 可能后面继续被叠加，再次取 //__MQ__ 之前的部分。
        int nextMedia = urlPart.indexOf(" //__MQ__");
        int nextVideo = urlPart.indexOf(" //__MQV__");
        int nextClock = urlPart.indexOf(" //__MQC__");
        int nextPage = urlPart.indexOf(" //__MQP__");
        int next = firstPositive(firstPositive(nextMedia, nextVideo), firstPositive(nextClock, nextPage));
        if (next >= 0) {
            urlPart = urlPart.substring(0, next).trim();
        }
        if (looksLikeMediaUrl(urlPart)) {
            return urlPart;
        }
        return "";
    }

    /**
     * 读取探针写入 title 的视频矩形。任何缺失、非数或过小矩形都回退整张网页纹理。
     */
    public static VideoCrop parseVideoCropFromTitle(String title) {
        if (title == null) {
            return VideoCrop.fullFrame();
        }
        int idx = title.lastIndexOf(VIDEO_MARKER);
        if (idx < 0) {
            return VideoCrop.fullFrame();
        }
        String tail = title.substring(idx + VIDEO_MARKER.length());
        int sep = tail.indexOf('|');
        if (sep < 0) {
            return VideoCrop.fullFrame();
        }
        String values = tail.substring(sep + 1).trim();
        int nextMarker = values.indexOf(" //__MQ");
        if (nextMarker >= 0) {
            values = values.substring(0, nextMarker).trim();
        }
        String[] parts = values.split(",");
        if (parts.length != 4) {
            return VideoCrop.fullFrame();
        }
        try {
            float u0 = clamp01(Float.parseFloat(parts[0]));
            float v0 = clamp01(Float.parseFloat(parts[1]));
            float u1 = clamp01(Float.parseFloat(parts[2]));
            float v1 = clamp01(Float.parseFloat(parts[3]));
            if (!Float.isFinite(u0) || !Float.isFinite(v0) || !Float.isFinite(u1) || !Float.isFinite(v1)
                    || u1 - u0 < MIN_VIDEO_SPAN || v1 - v0 < MIN_VIDEO_SPAN) {
                return VideoCrop.fullFrame();
            }
            return new VideoCrop(u0, v0, u1, v1, true);
        } catch (NumberFormatException ignored) {
            return VideoCrop.fullFrame();
        }
    }

    /**
     * 页面自己改 title 时不会带探针标记；那种覆盖不能把已经识别出的视频矩形清掉。
     * 只有带 {@code //__MQV__} 的后续探测才会替换当前裁切。
     */
    public static String parsePageUrlFromTitle(String title) {
        if (title == null) {
            return "";
        }
        int idx = title.lastIndexOf(PAGE_MARKER);
        if (idx < 0) {
            return "";
        }
        String tail = title.substring(idx + PAGE_MARKER.length()).trim();
        int nextMarker = tail.indexOf(" //__MQ");
        if (nextMarker >= 0) {
            tail = tail.substring(0, nextMarker).trim();
        }
        return MediaReferences.automatic(tail) ? tail : "";
    }

    public static MediaClock parseMediaClockFromTitle(String title) {
        if (title == null) {
            return MediaClock.idle();
        }
        int idx = title.lastIndexOf(CLOCK_MARKER);
        if (idx < 0) {
            return MediaClock.idle();
        }
        String tail = title.substring(idx + CLOCK_MARKER.length()).trim();
        int nextMarker = tail.indexOf(" //__MQ");
        if (nextMarker >= 0) {
            tail = tail.substring(0, nextMarker).trim();
        }
        String[] parts = tail.split("\\|");
        if (parts.length < 2) {
            return MediaClock.idle();
        }
        try {
            float position = Float.parseFloat(parts[0]);
            boolean playing = "1".equals(parts[1].trim()) || "true".equalsIgnoreCase(parts[1].trim());
            if (!Float.isFinite(position) || position < 0.0f) {
                return MediaClock.idle();
            }
            return new MediaClock(position, playing, true);
        } catch (NumberFormatException ignored) {
            return MediaClock.idle();
        }
    }

    public static String buildPlaybackAlignScript(double positionSec, boolean playing) {
        double safe = Math.max(0.0, positionSec);
        return "(function(){try{"
                + "var target=" + safe + ",play=" + playing + ",best=null,bestScore=0;"
                + "document.querySelectorAll('video').forEach(function(v){try{"
                + "  var r=v.getBoundingClientRect();"
                + "  var score=r.width*r.height*((!v.paused&&v.readyState>=2)?2:1);"
                + "  if(score>bestScore){best=v;bestScore=score;}"
                + "}catch(e){}});"
                + "if(!best)return;"
                + "if(Math.abs((best.currentTime||0)-target)>(play?1.5:0.04)){try{best.currentTime=target;}catch(e){}}"
                + "try{best.muted=false;if(!(best.volume>0))best.volume=1;}catch(e){}"
                + "if(play){try{best.play();}catch(e){}}else{try{best.pause();}catch(e){}}"
                + "}catch(e){}})();";
    }

    public static VideoCrop mergeDetectedVideoCrop(VideoCrop previous, String titleOrConsole) {
        VideoCrop parsed = parseVideoCropFromTitle(titleOrConsole);
        if (parsed.detected()) {
            return parsed;
        }
        return previous != null ? previous : VideoCrop.fullFrame();
    }

    private static int firstPositive(int first, int second) {
        if (first < 0) {
            return second;
        }
        if (second < 0) {
            return first;
        }
        return Math.min(first, second);
    }

    private static float clamp01(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
