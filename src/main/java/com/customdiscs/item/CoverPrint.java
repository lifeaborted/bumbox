package com.customdiscs.item;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.audio.CoverArt;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Base64;

/** Создаёт предмет обложки альбома для станка записи (крафт из верстака удалён). */
public final class CoverPrint {
    private CoverPrint() {}

    public static ItemStack createCoverItem(DiscTrackData data) {
        if (data == null) return ItemStack.EMPTY;
        var cover = new ItemStack(CustomDiscsMod.ALBUM_COVER);
        cover.set(DataComponents.ITEM_NAME, Component.translatable("customdiscs.cover.name", data.displayName()));
        byte[] rgb = readArt(data.sha256());
        String art = rgb == null
            ? "#" + Integer.toHexString(data.labelColor() & 0xffffff)
            : Base64.getEncoder().encodeToString(rgb);
        cover.set(CustomDiscsMod.COVER_IMAGE, art);
        cover.set(CustomDiscsMod.COVER_SIZE, 1);
        if (rgb != null && data.sha256() != null && !data.sha256().isBlank()) {
            cover.set(CustomDiscsMod.COVER_HASH, data.sha256());
        }
        return cover;
    }

    private static byte[] readArt(String hash) {
        var cache = DiscCacheManager.serverCache();
        if (cache == null) return null;
        var path = cache.touchAndGet(hash);
        if (path.isEmpty()) return null;
        try (var file = new RandomAccessFile(path.get().toFile(), "r")) {
            return CoverArt.readFooter(file);
        } catch (IOException ignored) {
            return null;
        }
    }
}
