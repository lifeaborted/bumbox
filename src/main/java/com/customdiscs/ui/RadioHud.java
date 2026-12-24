package com.customdiscs.ui;

import com.customdiscs.audio.CoverArt;
import com.customdiscs.audio.CustomDiscSoundInstance;
import com.customdiscs.data.DiscTrackData;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.*;
import net.minecraft.client.gui.*;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import java.util.*;

public final class RadioHud {
    private static final int CYAN=0xff46fbea, RED=0xffff405e, INK=0xff080e19,
        WHITE=0xfff3fcff, MUTED=0xff97bfca, PANEL=0xe909101d;
    private static final ResourceLocation ART=ResourceLocation.fromNamespaceAndPath("customdiscs","radio_cover");
    private record Song(DiscTrackData data, CustomDiscSoundInstance sound, long offset) {}
    private static final Map<BlockPos,Song> songs=new LinkedHashMap<>();
    private static final Map<Song,Double> started=new IdentityHashMap<>();
    private static Song current;
    private static boolean textured;
    private static final float[] bars=new float[24];
    private static long sampleAt;
    private static double opened;

    public static void start(BlockPos pos, DiscTrackData data, CustomDiscSoundInstance sound, long offset) {
        songs.put(pos,new Song(data,sound,offset));
    }
    public static void stop(BlockPos pos) {
        Song old=songs.remove(pos);
        started.remove(old);
        if (old==current && current!=null) select(null,0);
    }
    public static void clear() {
        songs.clear();
        started.clear();
        select(null,0);
    }
    private static void select(Song next,double now) {
        if (textured) Minecraft.getInstance().getTextureManager().release(ART);
        textured=false;
        current=next;
        opened=now;
        sampleAt=-1;
        Arrays.fill(bars,0);
        if (next==null) return;
        byte[] rgb=next.sound.decoded().cover();
        if (rgb==null) return;
        int n=CoverArt.SIDE;
        NativeImage image=new NativeImage(n,n,false);
        for (int i=0;i<n*n;i++) {
            int p=i*3;
            image.setPixelRGBA(i%n,i/n,0xff000000 | (rgb[p]&255) | ((rgb[p+1]&255)<<8) | ((rgb[p+2]&255)<<16));
        }
        Minecraft.getInstance().getTextureManager().register(ART,new DynamicTexture(image));
        textured=true;
    }

    public static void render(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc=Minecraft.getInstance();
        if (mc.level==null || mc.player==null || songs.isEmpty()) return;
        double now=mc.level.getGameTime()+delta.getGameTimeDeltaPartialTick(false);
        Song next=null;
        double closest=Double.MAX_VALUE;
        for (var entry:songs.entrySet()) {
            Song s=entry.getValue();
            if (s.sound.decoded()==null || !mc.getSoundManager().isActive(s.sound)) continue;
            started.putIfAbsent(s,now);
            double distance=entry.getKey().distToCenterSqr(mc.player.position());
            if (distance<closest) { closest=distance; next=s; }
        }
        if (next!=current) select(next,now);
        if (current==null || mc.options.hideGui || mc.getDebugOverlay().showDebugScreen()) return;
        var d=current.data;
        double age=Math.max(0,now-opened)/20;
        double time=Math.max(0,now-started.get(current)+current.offset)/20.0;
        int total=Math.max(1,d.durationSec());
        if (time>=total) return;
        if ((long)(time*30)!=sampleAt) {
            sampleAt=(long)(time*30);
            current.sound.decoded().spectrum(time,bars);
        }
        Font f=mc.font;
        int width=g.guiWidth(), height=g.guiHeight();
        int right=width-7, top=mc.player.getActiveEffects().isEmpty()?7:58;
        String name=clip(f,d.displayName(),Math.min(190,width/2-18));
        int left=right-f.width(name)-22;
        g.fill(left,top,right,top+15,PANEL);
        g.fill(right-2,top,right,top+15,RED);
        for (int i=0;i<5;i++) {
            int u=left+3+3*i;
            int h=1+Math.round(8*bars[i*4]);
            g.fill(u,top+12-h,u+2,top+12,CYAN);
        }
        g.drawString(f,name,left+19,top+4,WHITE,false);
        g.fill(left,top+14,left+(int)((right-left)*time/total),top+15,CYAN);

        if (age>=7 || height<165) return;
        double t=Math.min(1,Math.min(age/.35,(7-age)/.4));
        int x=8-(int)(205*Math.pow(1-t,3)), y=Math.max(top+19,height/2-45);
        if (y+77>height-34) y=height-111;
        int end=x+190;
        g.fill(x,y,end-8,y+76,PANEL);
        for (int i=0;i<8;i++) g.fill(end-8+i,y+i,end-7+i,y+76-i,PANEL);
        g.fill(x,y,x+2,y+76,RED);
        g.fill(x+2,y,x+99,y+13,RED);
        for (int i=0;i<6;i++) g.fill(x+99+i,y,x+100+i,y+13-2*i,RED);
        g.drawString(f,"▶  ЭФИР  //  01",x+7,y+3,INK,false);
        String source=d.source().toUpperCase(Locale.ROOT);
        g.drawString(f,clip(f,source,68),x+111,y+4,CYAN,false);
        int a=x+8,b=y+19;
        g.fill(a-1,b-1,a+49,b+49,0xff345661);
        if (textured) g.blit(ART,a,b,48,48,0,0,64,64,64,64);
        else vinyl(g,a,b,d.labelColor());
        int tx=x+63;
        g.drawString(f,clip(f,d.title(),118),tx,y+19,WHITE,false);
        g.drawString(f,clip(f,d.artist().isBlank()?"Неизвестный артист":d.artist(),118),tx,y+31,MUTED,false);
        for (int i=0;i<bars.length;i++) {
            int u=tx+i*5, h=1+Math.round(11*bars[i]);
            g.fill(u,y+54-h,u+3,y+54,i>=19?RED:CYAN);
        }
        String clock=stamp((int)time)+" / "+stamp(total);
        if (sampleAt%30<20) g.fill(tx,y+60,tx+4,y+64,RED);
        g.drawString(f,clock,end-10-f.width(clock),y+59,MUTED,false);
        g.fill(a,y+70,end-10,y+72,0xff243745);
        g.fill(a,y+70,a+(int)(172*time/total),y+72,CYAN);
    }
    private static String stamp(int s) { return s/60+":"+(s%60<10?"0":"")+s%60; }
    private static String clip(Font f,String s,int w) {
        return f.width(s)<=w?s:f.plainSubstrByWidth(s,Math.max(0,w-f.width("…")))+"…";
    }
    private static void vinyl(GuiGraphics g,int x,int y,int color) {
        g.fill(x,y,x+48,y+48,0xff192838);
        for (int r=22;r>0;r-=2) {
            int c=r<=2?INK:r<=8?color|0xff000000:r%4==0?0xff25384b:INK;
            for (int i=-r;i<=r;i++) {
                int w=(int)Math.sqrt(r*r-i*i);
                g.fill(x+24-w,y+24+i,x+25+w,y+25+i,c);
            }
        }
    }
}
