package com.example.screen;

import com.example.audio.*;
import com.example.stagelink.StageClient;
import com.example.audio.queue.PlaybackMode;
import com.example.audio.soundfield.SoundfieldEngine;
import com.example.block.MusicConsoleBlockEntity;
import com.example.client.*;
import com.example.data.WorldSong;
import com.example.data.WorldPlaylist;
import com.example.network.*;
import com.example.network.ConsoleControlPacket.Action;
import com.example.screen.console.*;
import com.example.screen.console.MusicPlayerControlsLayout.Rect;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.*;

import static com.example.network.ConsoleQueueCommandPacket.Action.*;

public final class MusicConsoleScreen extends ConsoleSurface {
    private enum Page { LIBRARY, DISCOVER, STAGE, SETTINGS }
    private enum Popup { NONE, QUEUE, VOLUME, DETAILS, MORE, NAME, HELP }
    private Page page = Page.LIBRARY;
    private Popup popup = Popup.NONE;
    private MusicConsoleLayout layout;
    private int left, top, right, x0, x1, y0, bottom, bar, gap, row;
    private boolean small;
    private TextFieldWidget filter, onlineSearchField, stageUrlField, stageAudioField, api, cookie, name;
    private ConsoleDiscovery discovery;
    private boolean projecting, timeline;
    private boolean networkPage;
    private final NetworkDesk networkDesk=new NetworkDesk();
    private final ShowDesk show=new ShowDesk(this);
    List<WorldSong> showSongs() { return snapshot==null ? List.of() : snapshot.songs(); }
    String showSongName(String id) {
        var song=findPlatformSong(id);
        return song==null ? "曲目已移除" : song.name();
    }
    private final ScreeningDesk projector = new ScreeningDesk();
    private boolean microphones;
    private final MicDesk inputs=new MicDesk();
    private final LampDesk lights = new LampDesk(this);
    private final ConsoleSongFilter search = new ConsoleSongFilter();
    private final Map<String,Integer> indices = new HashMap<>();
    private final Set<String> selected = new LinkedHashSet<>();
    private WorldLibrarySnapshotPacket snapshot;
    private List<WorldSong> visible = List.of();
    private String lastFilter, playlist = "", renameId = "", lastClick = "";
    private WorldSong actionSong, current;
    private int tab, offset, queueOffset, queueRows, rememberedVolume = 80, seek = -1;
    private String recentUrl="";
    private boolean multi, advanced, lighting, overrideAudio, seeded;
    private long clickTime, lastRig, rigSeen, volumeUntil;
    private int localVolume;
    @Override public void onFilesDropped(java.util.List<java.nio.file.Path> files) {
        if (page == Page.DISCOVER && !files.isEmpty()) StageClient.importFiles(pos(),files);
        else showStatus("在「发现」页面拖入本地歌曲");
    }

    private boolean confirmSharing;
    private boolean accountConsent;
    private StageRigPacket seenRig;
    private int progress() {
        var be=handler.getBlockEntity();
        if (be!=null) return be.getDisplayPlayProgress();
        var rig=rig();
        if (rig==null) return 0;
        return rig.progress()+(rig.playing() ? (int)Math.clamp(System.currentTimeMillis()-rigSeen,0,7000) : 0);
    }
    private NeteaseSourceMode sourceMode;
    private Rect volumeButton;

    private static BlockPos stageTarget, focusLamp;
    private static long focusUntil;
    private static boolean focusMic;

    /** Pick a desk only. Channel selection and permission to record remain explicit. */
    public static void openMicrophones(BlockPos device) {
        focusMic=true;
        focusLamp=null;
        stageTarget=device;
        focusUntil=System.currentTimeMillis()+4000;
        com.example.network.OpenRemoteConsolePacket.from(device,device);
    }

    public static void openStage(BlockPos target,BlockPos device,boolean lamp) {
        focusMic=false;
        stageTarget=target;
        focusLamp=lamp ? device : null;
        focusUntil=System.currentTimeMillis()+4000;
        com.example.network.OpenRemoteConsolePacket.from(target,device);
    }

    public MusicConsoleScreen(MusicConsoleScreenHandler handler, PlayerInventory inventory, Text title) {
        super(handler,inventory,title);
        if (System.currentTimeMillis()<focusUntil && (focusLamp!=null || handler.getConsolePos().equals(stageTarget)
                || focusMic && handler.getConsolePos().getSquaredDistance(stageTarget)<=32*32)) {
            page=Page.STAGE; microphones=focusMic; lighting=focusLamp!=null;
            if (lighting) lights.focus(focusLamp);
        }
        focusMic=false;
        focusUntil=0;
    }

    boolean isLocalStage() { return client!=null && client.getServer()!=null; }
    BlockPos pos() { return handler.getConsolePos(); }
    double stageTime() { return (client.world.getTime()+tick)/20.0; }

    com.example.block.LightCue.Frame lightFrame(com.example.block.LightCue cue) {
        return StageColors.frame(pos().asLong(),cue,stageTime());
    }

    StageRigPacket rig() { return handler.rig(); }

    @Override void setup() {
        filter=makeField(120);
        show.setup();
        networkDesk.setup(this);
        onlineSearchField=makeField(1024);
        stageUrlField=makeField(4096);
        stageAudioField=makeField(4096);
        api=makeField(512);
        cookie=makeField(4096);
        cookie.setRenderTextProvider((text,start)->Text.literal("*".repeat(text.length())).asOrderedText());
        name=makeField(80);
        discovery=new ConsoleDiscovery(this,handler,onlineSearchField);
        readSettings();
        refreshRig();
        RequestSongListPacket.send(pos());
        WorldLibraryRequestPacket.send(pos());
    }

    private void refreshRig() {
        lastRig=System.currentTimeMillis();
        ConsoleControlPacket.send(pos(),Action.REQUEST_RIG);
    }

    @Override public void handledScreenTick() {
        super.handledScreenTick();
        if (seenRig!=rig()) {
            if (seenRig!=null && rig()!=null && (!seenRig.url().equals(rig().url()) || !seenRig.audio().equals(rig().audio()) || seenRig.lyrics()!=rig().lyrics())) {
                stageUrlField.setText(rig().lyrics() ? "" : rig().url());
                stageAudioField.setText(rig().audio());
                overrideAudio=!rig().audio().isBlank();
            }
            seenRig=rig();rigSeen=System.currentTimeMillis();
        }
        if (System.currentTimeMillis()-lastRig > (page==Page.STAGE || handler.getBlockEntity()==null ? 1800 : 6500)) refreshRig();
        if (!seeded && rig()!=null) {
            seeded=true;
            if (!rig().lyrics() && stageUrlField.getText().isEmpty()) {
                recentUrl=rig().url();
                stageUrlField.setText(rig().url());
            }
            if (stageAudioField.getText().isEmpty()) stageAudioField.setText(rig().audio());
            overrideAudio=!stageAudioField.getText().isBlank();
        }
    }

    public void onPlaylistImportProgress(PlaylistImportProgressPacket packet) {
        if (discovery!=null) discovery.onPlaylistImportProgress(packet);
    }
    public void onSongListUpdate(SongListUpdatePacket packet) { refreshCatalog(); }
    public void onPlatformStateUpdated() { refreshCatalog(); }

    private void refreshCatalog() {
        var next=handler.getWorldLibrarySnapshot();
        if (next==null || next==snapshot) return;
        if (snapshot!=null && snapshot.revision()==next.revision()) return;
        snapshot=next;
        indices.clear();
        for (int i=0;i<next.songs().size();i++) indices.put(next.songs().get(i).id(),i);
        selected.retainAll(indices.keySet());
        search.clear();
        lastFilter=null;
        if (!playlist.isEmpty() && activeList()==null) playlist="";
    }

    private WorldPlaylist activeList() {
        if (snapshot!=null) for (var p:snapshot.playlists()) if (playlist.equals(p.playlistId())) return p;
        return null;
    }

    private WorldSong findPlatformSong(String id) {
        Integer i=indices.get(id);
        return i==null ? null : snapshot.songs().get(i);
    }

    private void navigate(Page dest) {
        dismiss();
        page=dest;
        networkPage=false;
        networkDesk.reset();
        confirmSharing=false;
        offset=0;
        if (dest==Page.STAGE) refreshRig();
        if (dest==Page.SETTINGS) NeteaseAccountProfile.refreshAsyncIfNeeded(false);
    }

    private int volumePreview=-1;
    private boolean centerQueue;
    @Override void resetDrag() {
        seek=volumePreview=-1;
        lights.cancel();
        show.cancel();
    }

    @Override void dismiss() {
        accountConsent=false;
        unfocusText();
        guard.reset();
        popup=Popup.NONE;
        cancelDrag();
    }

    private void open(Popup value) {
        dismiss();
        popup=value;
        centerQueue=value==Popup.QUEUE;
    }

    private void rename(WorldSong song) {
        open(Popup.NAME);
        renameId=song==null ? "" : song.id();
        name.setMaxLength(song==null ? 32 : 80);
        name.setText(song==null ? consoleName() : song.name());
        focus(name);
    }

    private void commitName() {
        String text=name.getText().strip();
        if (text.isBlank()) return;
        ConsoleControlPacket.send(pos(),renameId.isEmpty() ? Action.RENAME_CONSOLE : Action.RENAME_SONG,renameId,text);
        dismiss();
    }

    private String consoleName() { return rig()==null ? "音乐控制台" : rig().name(); }

    @Override void drawDesk() {
        refreshCatalog();
        current=currentPlatformSong();
        layout=MusicConsoleLayout.calculate(width,height,popup==Popup.QUEUE);
        small=layout.compact();
        gap=small ? 8 : 15;
        row=small ? 22 : 29;
        int w=layout.windowWidth(), h=layout.windowHeight();
        left=(width-w)/2;
        right=left+w;
        top=(height-h)/2;
        x0=left+gap;
        x1=right-gap;
        y0=top+layout.headerHeight()+(small ? 6 : 11);
        bar=top+layout.playerTop();
        bottom=top+layout.contentBottom();
        fill(0,0,width,height,0x98030a15);
        box(left-2,top+3,w+4,h+1,0x75000000);
        box(left-1,top-1,w+2,h+2,LINE);
        box(left,top,w,h,BASE);
        header();
        switch (page) {
            case LIBRARY -> library();
            case DISCOVER -> discover();
            case STAGE -> stage();
            case SETTINGS -> settings();
        }
        player();
        if (popup!=Popup.NONE) overlays();
        toast(top+layout.headerHeight()+4);
    }

    private void header() {
        int h=layout.headerHeight(), cy=top+h/2;
        box(left,top,right-left,h,INK);
        fill(left,top+h-1,right-left,1,LINE);
        int[] wave={3,7,12,6,9,4};
        for(int i=0;i<wave.length;i++) fill(x0+3*i,cy-wave[i]/2,2,wave[i],i==4 ? GOLD : MINT);
        int step=small ? 35 : 52, start=width/2-2*step;
        if (over(x0,top,start-x0,h)) box(x0+20,cy-10,start-x0-22,20,PANEL);
        label(consoleName(),x0+23,cy-4,start-x0-37,TYPE);
        label("✎",start-13,cy-4,12,MUTE);
        hit(x0,top,start-x0,h,()->rename(null));
        if (over(x0,top,start-x0,h)) hint="重命名控制台";
        String[] nav={"曲库","发现","舞台","设置"};
        for (int i=0;i<4;i++) {
            int n=i,x=start+i*step;
            boolean active=i==page.ordinal(), hover=over(x,top,step,h);
            if (hover || active) box(x+2,cy-10,step-4,20,active ? JADE : PANEL);
            center(nav[i],x,cy-4,step,active ? MINT : TYPE);
            if (active) fill(x+step/2-6,top+h-2,12,2,MINT);
            hit(x,top,step,h,()->navigate(Page.values()[n]));
        }
        int rx=start+4*step+5;
        var stage=rig();
        if (stage!=null) {
            int end=x1-36;
            int lamps=stage.lamps().size();
            String full=stage.speakers()+" 音箱   "+stage.screens()+" 幕   "+lamps+" 灯";
            String info=full;
            if (tw(info)>end-rx) info=stage.speakers()+"声 "+stage.screens()+"幕 "+lamps+"灯";
            if (tw(info)>end-rx && stage.screens()==0) info=stage.speakers()+"声 "+lamps+"灯";
            if (tw(info)>end-rx) info="设备";
            label(info,Math.max(rx,end-tw(info)),cy-4,end-rx,stage.conflict() ? RED : DIM);
            if (over(rx,top,end-rx,h)) hint=stage.conflict() ? "附近控制台范围重叠，按最近距离归属" : full+"  ·  查看舞台设备";
            hit(rx,top,end-rx,h,()->navigate(Page.STAGE));
        }
        btn(x1-32,cy-8,15,16,"?",0,()->open(Popup.HELP));
        center("×",x1-11,cy-4,11,over(x1-13,top,16,h) ? RED : DIM);
        hit(x1-13,top,16,h,this::close);
    }

    private void changeTab(int value,String list) {
        if (!playlist.isBlank() && list.isEmpty()) filter.setText("");
        tab=value;
        playlist=list;
        selected.clear();
        multi=false;
        offset=0;
        lastFilter=null;
        guard.reset();
        unfocusText();
    }

    private void library() {
        int w=x1-x0, h=small ? 19 : 23;
        boolean lists=tab==2 && playlist.isEmpty();
        int tabs=small ? 111 : 164;
        if (playlist.isEmpty()) segments(x0,y0,tabs,h,new String[]{"全部","收藏","歌单"},tab,MINT,i->changeTab(i,""));
        else btn(x0,y0,tabs-3,h,"<  "+(activeList()==null ? "歌单" : activeList().name()),0,()->changeTab(2,""));
        int sx=x0+tabs+4;
        field(filter,sx,y0,x1-sx-(filter.getText().isEmpty()?0:19),h,lists ? "筛选歌单" : "搜索曲库   /",false);
        if (!filter.getText().isEmpty()) {
            btn(x1-17,y0+2,15,h-4,"×",0,()->filter.setText(""));
        }
        int y=y0+h+5;
        if (snapshot==null) { empty("同步曲库中","",null); return; }
        if (lists) { playlists(y); return; }
        if (!filter.getText().equals(lastFilter)) {
            var p=activeList();
            var ids=p!=null ? p.trackSongIds() : tab==1 ? snapshot.favoriteSongIds() : snapshot.librarySongIds();
            visible=search.filter(ids.stream().map(this::findPlatformSong).filter(Objects::nonNull).toList(),filter.getText());
            if (lastFilter!=null) offset=0;
            lastFilter=filter.getText();
            selected.retainAll(visible.stream().map(WorldSong::id).toList());
        }
        if (visible.isEmpty()) {
            if (!lastFilter.isBlank()) empty("没有匹配的歌曲","清除筛选",()->filter.setText(""));
            else if (tab==1) empty("还没有收藏","回到曲库",()->changeTab(0,""));
            else if (!playlist.isEmpty()) empty("这张歌单还是空的","返回曲库",()->changeTab(0,""));
            else {
                var cfg=NeteaseAudioSourceConfig.get();
                boolean ready=cfg.isAccountBridge() ? cfg.hasCookie() : !cfg.getApiBaseUrl().isBlank();
                boolean silent=rig()!=null && rig().speakers()==0;
                empty(!ready ? "扫码登录或粘贴直链" : silent ? "放置音箱即可自动连接" : "让舞台响起来",
                        ready ? "去搜第一首歌" : "登录与导入",this::firstSong);
            }
            return;
        }
        if (!multi) {
            btn(x0,y,56,18,"播放全部",MINT,()->libraryCommand(PLAY_LIBRARY,visible,0));
            label(visible.size()+" 首"+(small ? "" : "    /    双击播放"),x0+64,y+5,w-125,DIM);
        } else {
            btn(x0,y,36,18,"全选",0,()->visible.forEach(song->selected.add(song.id())));
            btn(x0+38,y,32,18,"反选",0,()->visible.forEach(song->{if(!selected.add(song.id()))selected.remove(song.id());}));
            btn(x0+72,y,32,18,"清空",0,selected.isEmpty()?null:selected::clear);
            btn(x0+106,y,42,18,"加队尾",0,selected.isEmpty()?null:()->batch(false));
            String remove=playlist.isEmpty() ? "删出曲库" : "移出歌单";
            if (selected.isEmpty()) btn(x0+150,y,53,18,remove,0,null);
            else danger(x0+150,y,53,remove,"batch"+selected.hashCode(),()->batch(true));
            label("已选 "+selected.size(),x0+207,y+5,w-252,DIM);
        }
        btn(x1-42,y,42,18,multi ? "完成" : "多选",multi ? LILAC : 0,()->{ multi=!multi;selected.clear(); });
        songRows(y+22,false,visible);
    }

    private void batch(boolean delete) {
        if (selected.isEmpty()) { showStatus("先选几首歌"); return; }
        libraryCommand(delete ? playlist.isEmpty() ? DELETE_LIBRARY : REMOVE_FROM_LIST : APPEND_LIBRARY,
                visible.stream().filter(s->selected.contains(s.id())).distinct().toList(),0);
        selected.clear();
        multi=false;
    }

    private void libraryCommand(ConsoleQueueCommandPacket.Action action,List<WorldSong> songs,int index) {
        if (songs.isEmpty() || snapshot==null) return;
        if (action==APPEND_LIBRARY && queueSize()+songs.size()>4096) { showStatus("队列空间不足"); return; }
        var ids=songs.stream().map(s->indices.get(s.id())).toList();
        if (ids.contains(null)) { showStatus("曲库已更新，请重新选择"); return; }
        ConsoleQueueCommandPacket.send(new ConsoleQueueCommandPacket(pos(),action,snapshot.revision(),0,index,
                action==REMOVE_FROM_LIST ? playlist : "",null,List.of(),ids));
        if (action==APPEND_LIBRARY) showStatus("追加到队尾  ·  "+songs.size()+" 首");
    }

    private void playlists(int y) {
        String query=filter.getText().strip().toLowerCase(Locale.ROOT);
        var lists=snapshot.playlists().stream().filter(p->p.name().toLowerCase(Locale.ROOT).contains(query)).toList();
        if (lists.isEmpty()) {
            empty(query.isBlank() ? "把常听的歌单带进世界" : "没有匹配的歌单","发现与导入",()->navigate(Page.DISCOVER));
            return;
        }
        int n=window(y,lists.size());
        for(int i=offset;i<Math.min(offset+n,lists.size());i++,y+=row) {
            var p=lists.get(i);
            int end=x1-6;
            stripe(y,false);
            hit(x0,y,end-x0,row,()->{ filter.setText(""); changeTab(2,p.playlistId()); });
            label(p.name()+"  /  "+p.trackSongIds().size(),x0+8,y+(row-8)/2,end-x0-115,TYPE);
            btn(end-100,y+(row-18)/2,47,18,"播放",0,()->libraryCommand(PLAY_LIBRARY,
                    p.trackSongIds().stream().map(this::findPlatformSong).filter(Objects::nonNull).toList(),0));
            if (!p.playlistId().equals("pl_imported_singles"))
                danger(end-49,y+(row-18)/2,45,"删除","list"+p.playlistId(),
                        ()->ConsoleControlPacket.send(pos(),Action.REMOVE_PLAYLIST,p.playlistId(),p.playlistId()));
        }
    }

    private int window(int y,int total) {
        int count=Math.max(1,(bottom-y)/row);
        int max=Math.max(0,total-count);
        offset=Math.clamp(offset,0,max);
        scroll=d->offset=Math.clamp(offset+d*2,0,max);
        track(x1-3,y,row*count,total,count,offset,v->offset=v);
        return count;
    }

    void track(int x,int y,int h,int total,int rows,int first,java.util.function.IntConsumer move) {
        if (total<=rows) return;
        int size=Math.max(9,h*rows/total);
        fill(x,y,2,h,LINE);
        fill(x,y+(h-size)*first/(total-rows),2,size,MINT);
        hit(x-3,y,7,h,()->{
            drag=()->move.accept(Math.clamp((my-y-size/2)*(total-rows)/Math.max(1,h-size),0,total-rows));
            drag.run();
        });
    }

    private void stripe(int y,boolean active) {
        boolean hover=over(x0,y,x1-x0-6,row);
        if (hover || active) box(x0,y,x1-x0-6,row-1,active ? JADE : PANEL);
        else fill(x0,y+row-1,x1-x0-6,1,0xff202c3d);
        if (active) fill(x0,y+4,2,row-9,MINT);
    }

    private void songRows(int y,boolean online,List<WorldSong> songs) {
        int n=window(y,songs.size()), end=x1-8;
        for (int i=offset;i<Math.min(songs.size(),offset+n);i++,y+=row) {
            int index=i;
            WorldSong song=songs.get(i);
            boolean marked=!online && multi, playing=current!=null && song.id().equals(current.id());
            boolean hover=over(x0,y,end-x0,row);
            boolean fav=isFavorite(song.id());
            int mid=y+row/2;
            stripe(y,marked ? selected.contains(song.id()) : playing);
            label(marked ? (selected.contains(song.id()) ? "[x]" : "[ ]") : playing ? "III" : ""+(i+1),
                    x0+6,mid-4,23,playing ? MINT : MUTE);
            int art=row-6;
            if (!small) drawAlbumArt(canvas,song.albumPic(),x0+30,y+3,art);
            int tx=x0+(small ? 27 : 37+art), space=end-tx-((online || hover) && !marked ? 122 : 63);
            label(song.name(),tx,mid-4,small ? space : space*3/5,playing ? MINT : TYPE);
            if (!small) label(song.artist(),tx+space*3/5+4,mid-4,space*2/5-4,DIM);
            hit(x0,y,end-x0,row,()->{
                if (marked) {
                    if (!selected.add(song.id())) selected.remove(song.id());
                    guard.reset();
                } else if (online) result(song,INSERT_NOW);
                else {
                    if (lastClick.equals(song.id()) && now-clickTime<350) {
                        libraryCommand(PLAY_LIBRARY,songs,index);
                        clickTime=0;
                    } else {
                        lastClick=song.id();
                        clickTime=now;
                    }
                }
            });
            if (marked) continue;
            if (online) {
                boolean in=indices.containsKey(song.id());
                btn(end-118,mid-9,32,18,"插播",MINT,()->result(song,INSERT_NOW));
                btn(end-84,mid-9,32,18,"下首",0,()->result(song,INSERT_NEXT));
                if (in) center("已入库",end-50,mid-4,33,MINT);
                else btn(end-50,mid-9,32,18,"入库",0,()->{
                    AddSongPacket.send(pos(),song.toSongInfo());showStatus("正在加入曲库  ·  "+song.name());
                });
            } else if (hover) {
                btn(end-115,mid-9,29,18,"播放",MINT,()->{
                    if (online) result(song,INSERT_NOW); else libraryCommand(PLAY_LIBRARY,songs,index);
                });
                btn(end-84,mid-9,34,18,"下首",0,()->result(song,INSERT_NEXT));
                btn(end-48,mid-9,26,18,online ? "入库" : "···",0,()->{
                    if (online) AddSongPacket.send(pos(),song.toSongInfo());
                    else { actionSong=song;open(Popup.MORE); }
                });
                if (mx<end-115 && (small || tw(song.name())>space*3/5)) hint=song.name()+"  /  "+song.artist();
            } else label(formatTime(MusicPlayerPresentation.resolveDurationMs(0,song.duration())),end-59,mid-4,37,MUTE);
            heart(end-11,mid,fav,()->favorite(song));
        }
    }

    private void result(WorldSong song,ConsoleQueueCommandPacket.Action action) {
        if (queueSize()>=4096 && action!=FAVORITE_RESULT) { showStatus("队列已满");return; }
        ConsoleQueueCommandPacket.send(new ConsoleQueueCommandPacket(pos(),action,-1,0,0,"",null,List.of(song)));
        if (action==INSERT_NEXT) showStatus("下一首  ·  "+song.name());
    }

    private void favorite(WorldSong song) {
        if (!indices.containsKey(song.id())) { result(song,FAVORITE_RESULT);return; }
        WorldLibraryCommandPacket.send(new WorldLibraryCommandPacket(pos(),WorldLibraryCommandPacket.Action.SET_FAVORITE,
                snapshot.revision(),song.id(),"",!isFavorite(song.id())));
    }

    private void firstSong() {
        navigate(Page.DISCOVER);
        focus(onlineSearchField);
    }

    private void login() {
        var cfg=NeteaseAudioSourceConfig.get().copy();
        cfg.setMode(NeteaseSourceMode.ACCOUNT_BRIDGE);
        sourceMode=cfg.getMode();
        NeteaseAudioSourceConfig.save(cfg);
        client.setScreen(new NeteaseQrLoginScreen(this));
    }

    private void discover() {
        int h=small ? 20 : 25;
        boolean clear=!onlineSearchField.getText().isEmpty() || !discovery.onlineSearchResults.isEmpty();
        field(onlineSearchField,x0,y0,x1-x0-(clear ? 82 : 60),h,"歌名、歌手或分享链接",false);
        if (clear) btn(x1-79,y0,20,h,"×",0,()->{
            discovery.clearResults();onlineSearchField.setText("");offset=0;focus(onlineSearchField);
        });
        btn(x1-56,y0,56,h,discovery.actionLabel(),MINT,this::submit);
        int y=y0+h+5;
        if (discovery.onlineSearchResults.isEmpty()) {
            var storage=StageClient.storage();
            boolean uploading=storage!=null && storage.mode()==2;
            btn(x0,y,68,18,uploading?"选歌并上传":"选择文件",uploading?GOLD:0,()->StageClient.choose(pos()));
            btn(x0+72,y,72,18,StageClient.enabled() ? "关闭共听" : confirmSharing ? "确认允许" : "联机共听",
                    StageClient.enabled() ? MINT : LILAC,()->{
                        if (StageClient.enabled() || confirmSharing) {
                            StageClient.consent(!StageClient.enabled());
                            confirmSharing=false;
                        } else confirmSharing=true;
                    });
            label(confirmSharing ? "允许直连、暴露 IP 并分享缓存" : StageClient.status(),
                    x0+150,y+5,x1-x0-150,confirmSharing ? LILAC : DIM);
            var cfg=NeteaseAudioSourceConfig.get();
            boolean login=cfg.isAccountBridge() && !cfg.hasCookie();
            if(login && !discovery.onlineSearching) empty("登录网易云或直接粘贴网址","扫码登录",this::login);
            else empty(discovery.onlineSearching ? "正在搜索…" : "发现下一首","",null);
            btn(x0,bottom-19,65,18,cfg.isAccountBridge() ? "账号直连" : "匿名中转",
                    cfg.isAccountBridge() ? MINT : LILAC,()->navigate(Page.SETTINGS));
            String info=cfg.isAccountBridge() && !cfg.hasCookie() ? "扫码登录网易云" :
                    !cfg.isAccountBridge() && cfg.getApiBaseUrl().isBlank() ? "去设置配置音源" : "歌单与音频直链";
            label(info,x0+72,bottom-14,x1-x0-144,DIM);
            hit(x0+70,bottom-19,x1-x0-144,18,login ? this::login : ()->navigate(Page.SETTINGS));
            label("拖入音频",x1-58,bottom-14,58,DIM);
        } else {
            label("搜索结果   /   "+discovery.onlineSearchResults.size(),x0,y+5,x1-x0-82,DIM);
            if (discovery.onlineSearchHasMore) btn(x1-67,y,67,18,"加载更多",0,()->discovery.submitOnlineSearch(true));
            songRows(y+22,true,discovery.onlineSearchResults.stream().map(WorldSong::fromSongInfo).toList());
        }
    }

    private void submit() {
        offset=0;
        unfocusText();
        discovery.submit();
    }

    BlockPos viewer() { return client.player.getBlockPos(); }
    float yaw() { return client.player.getYaw(); }

    int coverColor() {
        if (current==null) return -1;
        var art=AlbumArtCache.getInstance().getOrLoad(current.albumPic());
        if (art==null || art.texture().getImage()==null) return -1;
        var image=art.texture().getImage();
        int best=0, score=-1;
        for(int x=0;x<16;x++) for(int y=0;y<16;y++) {
            int c=image.getColorArgb(x*image.getWidth()/16,y*image.getHeight()/16);
            int r=c>>16&255,g=c>>8&255,b=c&255;
            int value=Math.max(r,Math.max(g,b));
            int weight=value-Math.min(r,Math.min(g,b))+value/3;
            if (weight>score) { best=c&0xffffff;score=weight; }
        }
        return best;
    }

    private void stage() {
        int w=x1-x0, h=small ? 18 : 22;
        int tabs=Math.min(w-(lighting ? 184 : 70),small ? 167 : 212);
        segments(x0,y0,tabs,h,new String[]{"巨幕","灯光","话筒","演出"},timeline ? 3 : microphones ? 2 : lighting ? 1 : 0,GOLD,i->{
            timeline=i==3;
            if (timeline) show.open();
            microphones=i==2;
            projecting=false;
            projector.reset();
            inputs.reset();
            lighting=i==1;
            unfocusText();
        });
        var rig=rig();
        if (rig==null) { empty("正在连接舞台","重试",this::refreshRig);return; }
        int y=y0+h+5;
        var film=StageClient.screening();
        boolean broadcast=film!=null && film.find(pos())!=null;
        String state=broadcast ? "同屏放映" : rig.lyrics() ? "歌词" : rig.url().isBlank() ? "熄屏" : "网页同看";
        String info=lighting ? (rig.truncated() ? "仅显示前 512 灯" : rig.lamps().size()+" 盏灯  /  "+rig.name()) :
                rig.screens()+" 块巨幕   /   "+state;
        int start=x0+tabs+5;
        danger(x1-64,y0,64,"全场待机","standby",()->{
            ConsoleControlPacket.send(pos(),Action.STANDBY);
            stageUrlField.setText("");stageAudioField.setText("");overrideAudio=false;showStatus("全场待机  ·  已请求停止播放、熄屏和关灯");
        });
        if (timeline) {
            int space=x1-68-start;
            if (space>40 && !showingToast()) label("演出时间轴",start,y0+(h-8)/2,space,LILAC);
            show.draw(x0,y,w,bottom-y);
            return;
        }
        if(microphones) {
            inputs.draw(this,x0,y,w,bottom-y);
            return;
        }
        int room=x1-start-(lighting ? 184 : 69);
        if (!showingToast() && room>25) label(info,start,y0+(h-8)/2,room,GOLD);
        if (lighting) btn(x1-180,y0,44,h,lights.scenes ? "返回" : "场景",lights.scenes ? GOLD : 0,lights::switchDeck);
        if (lighting) btn(x1-133,y0,65,h,lights.pro ? "极速演出" : "专业编排",MINT,lights::switchMode);
        if (lighting) {
            lights.draw(x0,y,x1,bottom,small);
            return;
        }
        int dy=small ? 22 : 31;
        segments(x0,y,w,h,new String[]{"歌词","网页同看","熄屏","同屏放映"},projecting ? 3 : rig.lyrics() ? 0 : rig.url().isBlank() ? 2 : 1,MINT,i->{
            projecting=i==3;
            projector.reset();
            if(projecting) { unfocusText(); return; }
            if (i==0) {
                StageLyricsPresenter.requestShow(pos(),this::showStatus);
                ConsoleControlPacket.send(pos(),Action.SHOW_STAGE_LYRICS);
            } else if (i==1) {
                if (stageUrlField.getText().isBlank()) { focus(stageUrlField);return; }
                pushWeb();
            } else {
                ConsoleControlPacket.send(pos(),Action.PUSH_STAGE,"","");
                stageAudioField.setText(""); overrideAudio=false;
                showStatus("已请求熄屏");
            }
            refreshRig();
        });
        y+=dy;
        if (projecting) {
            projector.draw(this,x0,y,w,bottom-y);
            return;
        }
        field(stageUrlField,x0,y,w-119,h,"网址或粘贴分享链接",false);
        btn(x1-116,y,65,h,"远程操控",MINT,this::openStagePreview);
        btn(x1-48,y,48,h,"推送",GOLD,this::pushWeb);
        y+=dy;
        btn(x0,y,55,h,"B站搜索",0,()->stageUrlField.setText("https://search.bilibili.com/"));
        if (!recentUrl.isBlank()) btn(x0+106,y,45,h,"最近",0,()->stageUrlField.setText(recentUrl));
        btn(x0+58,y,45,h,"必应",0,()->stageUrlField.setText(StagePreviewScreen.DEFAULT_HOME));
        btn(x1-90,y,90,h,overrideAudio ? "收起独立音轨" : "+ 独立音轨",0,()->{overrideAudio=!overrideAudio;unfocusText();});
        y+=dy;
        if (overrideAudio) {
            field(stageAudioField,x0,y,w,h,"音频地址，留空跟随网页",false);
            y+=dy;
        }
        if (bottom-y>=h+4) {
            int mode=rig.display()==ScreenDisplayMode.CINEMA ? 0 : 1;
            label("屏幕交互",x0,y+(h-8)/2,62,DIM);
            segments(x0+64,y,w-64,h,new String[]{"影院 · 只看","演出 · 可操作"},mode,LILAC,i->{
                ConsoleControlPacket.send(pos(),Action.SET_SCREEN_DISPLAY_MODE,"",ScreenDisplayMode.values()[i].name());
                refreshRig();
            });
            y+=dy;
        }
        if (bottom-y>24) {
            label(rig.screens()==0 ? "尚未连接巨幕" : rig.lyrics() ? "歌词跟随当前曲目" : rig.url(),x0,y+6,w,DIM);
        }
    }

    private void pushWeb() {
        String value=ConsoleInput.web(stageUrlField.getText());
        String raw=overrideAudio ? stageAudioField.getText().strip() : "";
        String audio=raw.isEmpty() ? "" : ConsoleInput.web(raw);
        if (value.isEmpty() || !raw.isEmpty() && audio.isEmpty()) {
            showStatus("请使用不含授权信息的公开网页和音轨地址");
            return;
        }
        recentUrl=value;
        stageUrlField.setText(value);
        ConsoleControlPacket.send(pos(),Action.PUSH_STAGE,value,audio);
        showStatus(audio.isEmpty() ? "已请求推送网页" : "已请求推送网页和独立音轨");
    }

    private void readSettings() {
        var cfg=NeteaseAudioSourceConfig.get();
        sourceMode=cfg.getMode();
        api.setText(cfg.getApiBaseUrl());
        cookie.setText("");
    }

    private void saveSource() {
        var cfg=NeteaseAudioSourceConfig.get();
        cfg.setApiBaseUrl(api.getText().strip());
        cfg.setMode(sourceMode);
        String secret=cookie.getText().strip();
        if (!secret.isBlank()) cfg.setCookie(secret);
        NeteaseAudioSourceConfig.save(cfg);
        NeteaseAccountProfile.clear();
        if (cfg.hasCookie() && cfg.isAccountBridge()) NeteaseAccountProfile.refreshAsyncIfNeeded(true);
        readSettings();
        unfocusText();
        showStatus("已保存音源设置");
    }

    private void settings() {
        if (networkPage) {
            networkDesk.draw(this,x0,y0,x1-x0,bottom-y0,()->{networkPage=false;networkDesk.reset();});
            return;
        }
        int w=x1-x0, h=small ? 18 : 22, step=small ? 23 : 33;
        var cfg=NeteaseAudioSourceConfig.get().copy();
        int y=y0;
        label(advanced ? "高级音源" : "音源与声场",x0,y+5,w-163,MINT);
        if (!advanced) btn(x1-158,y,78,18,"联机与同屏",LILAC,()->{ networkPage=true; unfocusText(); });
        btn(x1-76,y,76,18,advanced ? "返回设置" : "高级音源 >",0,()->{
            advanced=!advanced;
            accountConsent=false;
            unfocusText();
        });
        y+=step;
        if (advanced) {
            if (accountConsent) {
                label("本次连接  /  账号曲目共享",x0,y+3,w,GOLD);
                y+=19;
                label("服务器可请求你账号的临时播放链接。",x0,y,w,TYPE);
                label("全服玩家都能收到，包括稍后加入的人。",x0,y+14,w,TYPE);
                label("不发送 Cookie。撤回后已收到的链接仍可用。",x0,y+28,w,DIM);
                boolean ready=cfg.isAccountBridge() && cfg.hasCookie();
                label(ready ? "仅分享已获授权的音乐" : "请先保存账号直连设置并登录",x0,y+46,w,ready ? MINT : GOLD);
                btn(x0,y+63,68,h,"取消",0,()->accountConsent=false);
                btn(x1-99,y+63,99,h,"允许本次共享",GOLD,ready ? ()->{
                    accountConsent=false;
                    showStatus(SharedPlayUrlPacket.volunteer() ? "本次连接已开启账号曲目共享" : "未能开启，请检查连接和音源");
                } : null);
                return;
            }
            segments(x0,y,w,h,new String[]{"账号直连","匿名中转"},sourceMode==NeteaseSourceMode.ACCOUNT_BRIDGE ? 0 : 1,LILAC,
                    i->sourceMode=i==0 ? NeteaseSourceMode.ACCOUNT_BRIDGE : NeteaseSourceMode.REMOTE_PUBLIC);
            y+=step;
            field(api,x0,y,w,h,"中转 API 地址",false);
            y+=step;
            field(cookie,x0,y,w-71,h,"Cookie  ·  留空保留",true);
            danger(x1-68,y,68,"清除凭据","cookie",()->{
                cookie.setText("");cfg.setCookie("");NeteaseAudioSourceConfig.save(cfg);
                NeteaseAccountProfile.clear();showStatus("已清除 Cookie");
            });
            y+=step;
            btn(x0,y,68,h,"保存音源",MINT,this::saveSource);
            btn(x0+73,y,62,h,"重新读取",0,()->{NeteaseAudioSourceConfig.reload();readSettings();});
            label("Cookie 仅用于直连",x0+145,y+(h-8)/2,w-145,DIM);
            y+=step;
            boolean sharing=PlaybackSharing.CLIENT.enabled();
            btn(x0,y,91,h,sharing ? "撤回账号共享" : "账号共享  >",sharing ? GOLD : 0,()->{
                unfocusText();
                if (sharing) {
                    PlaybackSharing.CLIENT.stop(true);
                    showStatus("已停止向服务器提供播放链接");
                } else accountConsent=true;
            });
            label(sharing ? "全服可用  ·  断开后关闭" : "默认关闭  ·  仅本次连接",x0+99,y+(h-8)/2,w-99,sharing ? GOLD : DIM);
            return;
        }
        var user=NeteaseAccountProfile.get();
        boolean logged=cfg.hasCookie();
        String account=logged ? user.hasUser() ? user.summaryLine() : "已保存登录凭据" : "网易云音乐";
        label(account+(cfg.isAccountBridge() ? "" : "   /   中转"),x0,y+(h-8)/2,w-131,TYPE);
        if (logged) danger(x1-122,y,48,"退出","signout",()->{
            cfg.setCookie("");
            NeteaseAudioSourceConfig.save(cfg);
            NeteaseAccountProfile.clear();
            cookie.setText("");
        });
        btn(x1-70,y,70,h,logged ? "重新扫码" : "扫码登录",MINT,this::login);
        y+=step;
        String[] quality={"standard","exhigh","lossless","hires","jymaster","sky"};
        if (!cfg.isAccountBridge()) {
            label("首选音质与试听片段仅限账号直连",x0,y+4,w,MUTE);
            y+=2*step;
        } else {
        label("首选音质",x0,y+4,w-110,DIM);
        btn(x1-99,y,99,18,cfg.isRejectTrialInAccountMode() ? "试听片段  跳过" : "试听片段  允许",0,()->{
            cfg.setRejectTrialInAccountMode(!cfg.isRejectTrialInAccountMode());
            showStatus("试听设置已生效");
            NeteaseAudioSourceConfig.save(cfg);
        });
        y+=step;
        segments(x0,y,w,h,new String[]{"标准","极高","无损","Hi-Res","母带","环绕"},
                Arrays.asList(quality).indexOf(cfg.getPreferredQuality()),MINT,i->{
            cfg.setPreferredQuality(quality[i]);
            showStatus("已生效  ·  "+NeteaseAudioSourceConfig.qualityDisplayName(quality[i]));
            NeteaseAudioSourceConfig.save(cfg);
        });
        y+=step;
        }
        label("声场与巨幕",x0,y+4,w,DIM);
        y+=step-3;
        segments(x0,y,w,h,new String[]{"最高品质","均衡","流畅","最低负载"},
                ClientPerformanceConfig.mode().ordinal(),LILAC,i->{
            ClientPerformanceConfig.setMode(ClientPerformanceMode.values()[i]);
            StageBrowserHub.applyPerformanceMode();
            SoundfieldEngine.get().onPerformanceModeChanged();
        });
        y+=step;
        if (bottom-y>16) label(new String[]{"完整声场追踪  /  1080p","保留五次反射  /  1080p","降低追踪开销，保留完整音频处理","最低追踪预算  /  720p"}
                [ClientPerformanceConfig.mode().ordinal()],x0,y+4,w,DIM);
        if (bottom-y>48) label("空格 播放     Q 队列     / 搜索     1–4 切页     方向键 快进与音量",x0,bottom-16,w,MUTE);
    }

    private void heart(int x,int y,boolean active,Runnable action) {
        int color=active ? RED : over(x-9,y-9,18,18) ? TYPE : MUTE;
        int[] shape=active ? new int[]{54,127,127,62,28,8} : new int[]{54,73,65,34,20,8};
        glyph(x,y,color,shape,7);
        hit(x-9,y-9,18,18,action);
    }

    void glyph(int x,int y,int color,int[] bits,int width) {
        for (int i=0;i<bits.length;i++) for (int j=0;j<width;j++)
            if ((bits[i] & 1<<(width-1-j))!=0) fill(x+j-width/2,y+i-bits.length/2,1,1,color);
    }

    private void player() {
        int h=layout.playerBarHeight(), w=right-left;
        var controls=MusicPlayerControlsLayout.calculate(left,bar,w,h,small);
        int mid=controls.playPause().centerY();
        fill(left,bar,w,h,INK);
        int art=small ? 26 : 36;
        int ax=left+8;
        drawAlbumArt(canvas,current==null ? "" : current.albumPic(),ax,mid-art/2,art);
        hit(ax,mid-art/2,art,art,()->open(Popup.DETAILS));
        var be=handler.getBlockEntity();
        int tx=ax+art+6, tw=controls.favorite().x()-tx-1;
        hit(tx,mid-13,tw,26,()->open(Popup.DETAILS));
        if (over(ax,mid-art/2,art,art) || over(tx,mid-13,tw,26)) {
            box(ax,mid+art/2-12,art,12,0xce071222);
            center("详情",ax,mid+art/2-10,art,MINT);
            hint="查看歌曲详情";
        }
        label(current==null ? "未播放" : current.name(),tx,mid-10,tw,TYPE);
        String quality=PlaybackQualityState.getDisplay();
        label(current==null ? "M Q" : current.artist()+(quality.isBlank() || quality.equals("未知") ? "" : "  /  "+quality),tx,mid+3,tw,DIM);
        Rect f=controls.favorite();
        if(f.contains(mx,my)) { box(f.x(),f.y(),f.width(),f.height(),PANEL);hint="收藏 / 取消收藏"; }
        heart(f.centerX(),mid,current!=null && isFavorite(current.id()),()->{ if(current!=null) favorite(current); });
        transport(controls.previous(),-1,false);
        transport(controls.playPause(),0,be!=null ? be.isPlaying() : rig()!=null && rig().playing());
        transport(controls.next(),1,false);
        var mode=currentPlaybackMode();
        icon(controls.mode(),modeLabel(mode),new int[][]{{0,127,2,0,127,2,0},{62,65,1,5,3,64,62},
                {62,65,9,25,9,73,62},{67,38,20,8,20,38,67}}[mode.ordinal()],()->queueCommand(SET_MODE,0,0));
        volumeButton=controls.volume();
        icon(volumeButton,"音量  "+getMasterVolume()+"%  ·  滚轮微调",getMasterVolume()==0 ? new int[]{8,24,61,58,61,24,8} :
                new int[]{8,25,61,61,61,25,8},()->open(Popup.VOLUME));
        icon(controls.queue(),"播放队列  (Q)  "+queueSize(),new int[]{127,0,127,0,115,2,3},()->open(Popup.QUEUE));
        int length=resolvePlayerDurationMs(be);
        int pos=seek>=0 ? seek : progress();
        Rect p=controls.progress();
        int px=p.x()+(length>0 ? (int)(p.width()*Math.clamp((double)pos/length,0,1)) : 0);
        fill(p.x(),bar-2,p.width(),4,LINE);
        fill(p.x(),bar-2,px-p.x(),4,MINT);
        if (length>0) {
            dot(px,bar,p.contains(mx,my) || seek>=0 ? 4 : 2,MINT);
            if (p.contains(mx,my)) hint=formatTime(seekAt(p,length));
            hit(p.x(),p.y(),p.width(),p.height(),()->{
                drag=()->seek=seekAt(p,length);
                drag.run();
                release=()->{ seekTo(seekAt(p,length));seek=-1; };
            });
        }
        int start=controls.next().right(), room=controls.mode().x()-start;
        if (room<71) {
            center(formatTime(pos),start,mid-10,room,TYPE);
            center(formatTime(length),start,mid+2,room,DIM);
        } else center(formatTime(pos)+" / "+formatTime(length),start,mid-4,room,DIM);
        var fallback=scroll;
        scroll=d->{
            if (volumeButton.contains(mx,my)) setMasterVolume(getMasterVolume()-5*d);
            else if (fallback!=null && my<bar-6) fallback.accept(d);
        };
    }

    private void icon(Rect r,String title,int[] bits,Runnable action) {
        boolean hover=r.contains(mx,my);
        if (hover) { hint=title;box(r.x(),r.y(),r.width(),r.height(),PANEL); }
        glyph(r.centerX(),r.centerY(),hover ? MINT : TYPE,bits,7);
        hit(r.x(),r.y(),r.width(),r.height(),action);
    }

    private void transport(Rect r,int direction,boolean playing) {
        boolean hover=r.contains(mx,my);
        if (hover) {
            hint=direction==0 ? "播放 / 暂停  (Space)" : direction<0 ? "上一首  (Shift + ←)" : "下一首  (Shift + →)";
            box(r.x(),r.y(),r.width(),r.height(),PANEL);
        }
        int x=r.centerX(), y=r.centerY(), c=direction==0 ? INK : hover ? MINT : TYPE;
        if (direction==0) dot(x,y,r.width()/2-1,hover ? TYPE : MINT);
        if (playing) {
            fill(x-4,y-5,3,10,c);fill(x+2,y-5,3,10,c);
        } else {
            int sign=direction<0 ? -1 : 1;
            for(int i=0;i<7;i++) fill(x+(i-3)*sign,y-4+i*2/3,1,9-2*(i*2/3),c);
            if (direction!=0) fill(x+5*sign,y-4,2,9,c);
        }
        hit(r.x(),r.y(),r.width(),r.height(),()->ConsoleControlPacket.send(pos(),
                direction==0 ? Action.TOGGLE_PLAY_PAUSE : direction>0 ? Action.NEXT : Action.PREVIOUS));
    }

    private int seekAt(Rect p,int length) {
        return (int)(length*Math.clamp((mx-p.x())/(double)p.width(),0,1));
    }

    private void seekTo(int ms) {
        int length=resolvePlayerDurationMs(handler.getBlockEntity());
        if (length>0) ConsoleControlPacket.send(pos(),Action.SEEK,"",Integer.toString(Math.clamp(ms,0,length)));
    }

    private int queueSize() {
        return handler.getQueueState()==null ? 0 : handler.getQueueState().entries().size();
    }

    private void queueCommand(ConsoleQueueCommandPacket.Action action,long id,int index) {
        var q=handler.getQueueState();
        if (q==null) return;
        var mode=PlaybackMode.values()[(q.mode().ordinal()+1)%4];
        ConsoleQueueCommandPacket.send(new ConsoleQueueCommandPacket(pos(),action,q.revision(),id,index,"",mode,List.of()));
        if (action==SET_MODE) showStatus(modeLabel(mode));
    }

    private int playingIndex() {
        var q=handler.getQueueState();
        for(int i=0;i<queueSize();i++) if (q.entries().get(i).entryId()==q.currentEntryId()) return i;
        return -1;
    }

    private void locate() { queueOffset=Math.max(0,playingIndex()-queueRows/2); }

    private void overlays() {
        modal();
        int w=popup==Popup.QUEUE ? layout.queueDrawerWidth() : popup==Popup.VOLUME ? 152 : 224;
        int h=switch(popup) {
            case QUEUE -> bar-top-12;
            case VOLUME -> 37;
            case NAME -> 78;
            case DETAILS -> 145;
            case HELP -> 136;
            default -> 101;
        };
        int x=(width-w)/2, y=(height-h)/2;
        if (popup==Popup.VOLUME) { x=right-w-6;y=bar-h-8; }
        else if (popup==Popup.QUEUE) { if (!small) x=right-w-5;y=top+3; }
        fill(left,top,right-left,layout.windowHeight(),0x9003060c);
        box(x-1,y-1,w+2,h+2,HIGH);
        box(x,y,w,h,BASE);
        hit(x,y,w,h,this::unfocusText);
        if (popup==Popup.HELP) {
            label("键盘速查",x+12,y+10,w-43,MINT);
            btn(x+w-24,y+5,18,17,"×",0,this::dismiss);
            String[] keys={"Space","Q","/","1 – 4","←  →","↑  ↓"};
            String[] hints={"播放 / 暂停","播放队列","聚焦搜索","切换页面","快退 / 快进   Shift 切歌","调节音量"};
            for(int i=0;i<keys.length;i++) {
                label(keys[i],x+14,y+31+16*i,55,GOLD);
                label(hints[i],x+72,y+31+16*i,w-80,TYPE);
            }
            return;
        }
        if (popup==Popup.QUEUE) { drawer(x,y,w,h); return; }
        if (popup==Popup.VOLUME) {
            int volume=getMasterVolume(), sx=x+31, sy=y+17;
            btn(x+5,y+9,22,18,volume==0 ? "开" : "静",0,()->{
                if (volume>0) rememberedVolume=volume;
                setMasterVolume(volume==0 ? rememberedVolume : 0);
            });
            fill(sx,sy,83,3,LINE);
            fill(sx,sy,volume*83/100,3,MINT);
            dot(sx+volume*83/100,sy+1,3,MINT);
            label(volume+"%",sx+90,sy-3,32,TYPE);
            hit(sx-3,sy-9,90,20,()->{
                drag=()->volumePreview=Math.clamp((mx-sx)*100/83,0,100);
                drag.run();
                release=()->{drag.run();setMasterVolume(volumePreview);volumePreview=-1;};
            });
            scroll=d->setMasterVolume(getMasterVolume()-5*d);
        } else if (popup==Popup.NAME) {
            label(renameId.isEmpty() ? "控制台名称" : "歌曲名称",x+10,y+9,w-20,MINT);
            field(name,x+10,y+24,w-20,20,"输入名称",false);
            btn(x+10,y+50,95,19,"取消",0,this::dismiss);
            btn(x+110,y+50,104,19,"保存",MINT,this::commitName);
        } else if (popup==Popup.MORE) {
            label(actionSong.name(),x+12,y+10,w-44,TYPE);
            btn(x+w-24,y+5,19,18,"×",0,this::dismiss);
            btn(x+10,y+26,w-20,19,"加入队尾",MINT,()->{ libraryCommand(APPEND_LIBRARY,List.of(actionSong),0);dismiss(); });
            btn(x+10,y+49,w-20,19,"重命名",0,()->rename(actionSong));
            if (!playlist.isEmpty()) btn(x+10,y+72,w-20,19,"移出本歌单",0,()->{
                libraryCommand(REMOVE_FROM_LIST,List.of(actionSong),0);dismiss();
            });
            else danger(x+10,y+72,w-20,"从世界曲库删除","song"+actionSong.id(),()->{
                libraryCommand(DELETE_LIBRARY,List.of(actionSong),0);dismiss();
            });
        } else {
            drawAlbumArt(canvas,current==null ? "" : current.albumPic(),x+w/2-34,y+10,68);
            center(current==null ? "未播放" : current.name(),x+10,y+85,w-20,TYPE);
            if (current!=null) {
                center(current.artist()+(current.album().isBlank() ? "" : "  /  "+current.album()),x+9,y+100,w-18,DIM);
                if (!current.id().startsWith("local_")) center(PlaybackQualityState.getDisplay(),x+8,y+115,w-16,MINT);
            }
            btn(x+w-24,y+5,19,18,"×",0,this::dismiss);
        }
    }

    private void drawer(int x,int y,int w,int h) {
        var q=handler.getQueueState();
        int total=queueSize(), end=x+w-9;
        label("队列  "+total,x+9,y+11,85,MINT);
        btn(end-126,y+6,50,18,"定位",0,total==0 ? null : this::locate);
        if (total==0) btn(end-73,y+6,51,18,"清后续",0,null);
        else danger(end-73,y+6,51,"清后续","clear"+(q==null ? 0 : q.revision()),()->queueCommand(CLEAR_UP_NEXT,0,0));
        btn(end-20,y+6,20,18,"×",0,this::dismiss);
        if (total==0) { center("队列为空",x,y+h/2,w,DIM);return; }
        int rh=small ? 20 : 24;
        queueRows=(h-35)/rh;
        if (centerQueue) { locate(); centerQueue=false; }
        int max=Math.max(0,total-queueRows);
        queueOffset=Math.clamp(queueOffset,0,max);
        int current=playingIndex();
        scroll=d->queueOffset=Math.clamp(queueOffset+d*2,0,max);
        track(end+3,y+30,rh*queueRows,total,queueRows,queueOffset,v->queueOffset=v);
        for (int i=queueOffset;i<Math.min(queueOffset+queueRows,total);i++) {
            int index=i, yy=y+30+(i-queueOffset)*rh;
            var entry=q.entries().get(i);
            var song=findPlatformSong(entry.songId());
            boolean hover=over(x+5,yy,w-14,rh), edit=hover && i>current;
            if (hover || i==current) box(x+5,yy,w-14,rh-1,i==current ? JADE : PANEL);
            label(i==current ? "III" : ""+(i+1),x+9,yy+rh/2-4,26,i==current ? MINT : MUTE);
            label(song==null ? entry.songId() : song.name(),x+36,yy+rh/2-4,w-(edit ? 116 : 50),TYPE);
            hit(x+5,yy,w-14,rh,()->queueCommand(JUMP,entry.entryId(),index));
            if (edit) {
                int by=yy+rh/2-9;
                btn(end-65,by,20,18,"↑",0,i>current+1 ? ()->queueCommand(MOVE_ENTRY,entry.entryId(),index-1) : null);
                btn(end-43,by,20,18,"↓",0,i<total-1 ? ()->queueCommand(MOVE_ENTRY,entry.entryId(),index+1) : null);
                btn(end-21,by,20,18,"×",0,()->queueCommand(REMOVE_ENTRY,entry.entryId(),index));
            }
        }
    }

    private void empty(String title,String call,Runnable action) {
        int w=x1-x0, y=y0+(small ? 29 : 42), h=bottom-y-(page==Page.DISCOVER ? 21 : 4);
        if (page==Page.DISCOVER) {
            y=y0+(small ? 48 : 53);
            h=bottom-y-22;
            if (h<66) {
                if (h>=20) {
                    label(title,x0,y+6,w-88,DIM);
                    if (action!=null) btn(x1-80,y,80,19,call,MINT,action);
                }
                return;
            }
        }
        int mid=y+h/2, radius=Math.min(58,(h-12)/2);
        box(x0,y,w,h,0xff161f30);
        int cx=x0+w*7/10;
        for(int i=0;i<w/5-5;i++) {
            int px=x0+12+i*5;
            double u=(px-x0)/(double)w;
            int a=(int)(radius*(.06+.56*Math.pow(Math.sin(u*8+2.4),2))*(.6+.38*Math.sin(i*3.7)));
            if (u>.43) fill(px,mid-a,2,a*2,0xff33465f);
        }
        dot(cx,mid,radius,0xff526687);
        dot(cx,mid,radius-1,0xff101421);
        for(int r=radius-4;r>radius/3;r-=4) {
            for(int i=0;i<120;i++) {
                double a=i*Math.PI/60;
                int c=i%60<8 ? 0xff425571 : i%60<13 ? 0xff32435d : 0xff1e293c;
                fill(cx+(int)(Math.cos(a)*r),mid+(int)(Math.sin(a)*r),1,1,c);
            }
        }
        dot(cx,mid,radius/3+1,INK);
        dot(cx,mid,radius/3,MINT);
        dot(cx,mid,radius/5,0xff4bbba6);
        dot(cx,mid,3,INK);
        int sx=cx+radius-3, sy=mid-radius+10;
        for(int i=0;i<radius;i++) fill(sx-i/3,sy+i,3,2,TYPE);
        dot(sx,sy,6,0xff697f9e);
        dot(sx,sy,3,TYPE);
        box(sx-radius/3-2,sy+radius-5,7,10,GOLD);
        for(int i=0;i<3;i++) {
            int xx=i==0 ? cx-radius-10 : i==1 ? cx+radius+8 : cx-radius+4;
            int yy=mid+(i==0 ? -radius/2 : i==1 ? radius/3 : radius-5);
            glyph(xx,yy,i==0 ? GOLD : LILAC,new int[]{4,4,31,4,4},5);
        }
        int tx=x0+w/12;
        label("M Q    /    S T A G E",tx,mid-27,w/3,MINT);
        label(title,tx,mid-8,w*2/5,TYPE);
        if (action!=null) btn(tx,mid+10,80,20,call,MINT,action);
        else label("ONLINE   +   LOCAL",tx,mid+12,w/3,MUTE);
    }

    @Override boolean key(int key,boolean shift,boolean ctrl) {
        if (popup==Popup.NONE && page==Page.STAGE && timeline && getFocused()==null && show.key(key,shift)) return true;
        if (key==256) {
            if (popup!=Popup.NONE || accountConsent) dismiss();
            else if (getFocused()!=null) unfocusText();
            else close();
            return true;
        }
        if (getFocused()!=null) {
            if (key==257 || key==335) {
                var f=getFocused();
                unfocusText();
                if (f==onlineSearchField) submit();
                if (f==name) commitName();
                if (f==api || f==cookie) saveSource();
                if (f==stageUrlField || f==stageAudioField) pushWeb();
                return true;
            }
            return false;
        }
        if (popup!=Popup.NONE) {
            if (key==81 && popup==Popup.QUEUE) {dismiss();return true;}
            if ((popup!=Popup.QUEUE && popup!=Popup.VOLUME) || !(key==32 || key>=262 && key<=265)) return true;
        }
        if (key>=49 && key<=52) navigate(Page.values()[key-49]);
        else if (key==47 || ctrl && key==70) {
            if (page!=Page.DISCOVER) navigate(Page.LIBRARY);
            searchShortcut(key==47,page==Page.DISCOVER ? onlineSearchField : filter);
        } else if (key==32) ConsoleControlPacket.send(pos(),Action.TOGGLE_PLAY_PAUSE);
        else if (key==81) open(Popup.QUEUE);
        else if (key==265 || key==264) {
            int volume=Math.clamp(getMasterVolume()+(key==265 ? 5 : -5),0,100);
            setMasterVolume(volume);
            showStatus("主音量  "+volume+"%");
        }
        else if (key==262 || key==263) {
            if (shift) ConsoleControlPacket.send(pos(),key==262 ? Action.NEXT : Action.PREVIOUS);
            else seekTo(progress()+(key==262 ? 5000 : -5000));
        }
        else return false;
        return true;
    }

    @Override public void removed() {
        if (discovery!=null) discovery.close();
        networkDesk.reset();
        lights.cancel();
        show.cancel();
        super.removed();
    }

    @Override public boolean shouldPause() { return false; }

    private void openStagePreview() {
        String url = stageUrlField != null ? stageUrlField.getText() : "";
        if (url == null || url.isBlank()) {
            url = StagePreviewScreen.DEFAULT_HOME;
            if (stageUrlField != null) {
                stageUrlField.setText(url);
            }
        }
        url=ConsoleInput.web(url);
        if (url.isBlank()) {showStatus("网页地址无效");return;}
        if (client != null) {
            client.setScreen(new StagePreviewScreen(this, url, adopted -> {
                if (stageUrlField != null && adopted != null && !adopted.isBlank()) {
                    stageUrlField.setText(adopted);
                    recentUrl=adopted;
                    pushWeb();
                }
            }, handler.getConsolePos()));
        }
    }
    private WorldSong currentPlatformSong() {
        ConsoleQueueStatePacket queue = handler.getQueueState();
        if (queue != null) {
            for (var entry : queue.entries()) {
                if (entry.entryId() == queue.currentEntryId()) {
                    return findPlatformSong(entry.songId());
                }
            }
        }
        List<String> fallbackQueue = handler.getPlayQueue();
        int index = handler.getCurrentQueueIndex();
        if (fallbackQueue != null && index >= 0 && index < fallbackQueue.size()) {
            return findPlatformSong(fallbackQueue.get(index));
        }
        return null;
    }

    private void drawAlbumArt(DrawContext ctx, String url, int x, int y, int size) {
        ctx.fill(x, y, x + size, y + size, 0xFF2D2D33);
        AlbumArtCache.CachedTexture artwork = AlbumArtCache.getInstance().getOrLoad(url);
        if (artwork != null) {
            ctx.drawTexture(RenderLayer::getGuiTextured, artwork.id(), x, y, 0f, 0f,
                    size, size, artwork.width(), artwork.height(), artwork.width(), artwork.height());
            return;
        }
        ctx.fill(x,y,x+size,y+size,PANEL);
        dot(x+size/2,y+size/2,size*2/5,INK);
        dot(x+size/2,y+size/2,Math.max(2,size/6),MINT);
        dot(x+size/2,y+size/2,1,INK);
    }

    private boolean isFavorite(String songId) {
        WorldLibrarySnapshotPacket snapshot = handler.getWorldLibrarySnapshot();
        return snapshot != null && snapshot.favoriteSongIds().contains(songId);
    }

    private PlaybackMode currentPlaybackMode() {
        ConsoleQueueStatePacket queue = handler.getQueueState();
        return queue != null ? queue.mode() : PlaybackMode.REPEAT_ALL;
    }

    private String modeLabel(PlaybackMode mode) {
        return switch (mode) {
            case SEQUENTIAL -> "顺序";
            case REPEAT_ALL -> "列表循环";
            case REPEAT_ONE -> "单曲循环";
            case SHUFFLE -> "随机";
        };
    }

    private void setMasterVolume(int volume) {
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            return;
        }

        MusicConsoleBlockEntity be = handler.getBlockEntity();

        int clamped = Math.max(0, Math.min(100, volume));
        if (be != null) {
            be.setMasterVolume(clamped);
        }
        localVolume=clamped;
        volumeUntil=System.currentTimeMillis()+2000;
        SetMasterVolumePacket.send(consolePos, clamped);
    }

    private int getMasterVolume() {
        MusicConsoleBlockEntity be = handler.getBlockEntity();
        return volumePreview>=0 ? volumePreview : System.currentTimeMillis()<volumeUntil ? localVolume : be != null ? be.getMasterVolume() : rig()==null ? 100 : rig().volume();
    }

    private int resolvePlayerDurationMs(MusicConsoleBlockEntity be) {
        WorldSong current = currentPlatformSong();
        long metadataDuration = current != null ? current.duration() : 0L;
        if (metadataDuration <= 0L) {
            metadataDuration = 0;
        }
        return MusicPlayerPresentation.resolveDurationMs(
                be != null ? be.getTotalDuration() : rig()!=null ? rig().duration() : 0,
                metadataDuration);
    }

    private String formatTime(int ms) {
        int totalSec = Math.max(0, ms / 1000);
        int min = totalSec / 60;
        int sec = totalSec % 60;
        return String.format("%02d:%02d", min, sec);
    }

    private String trim(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxLen) {
            return text;
        }
        return text.substring(0, maxLen - 1) + "...";
    }

}
