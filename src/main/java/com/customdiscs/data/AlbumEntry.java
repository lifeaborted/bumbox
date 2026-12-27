package com.customdiscs.data;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

import java.util.List;

/** Одна пластинка внутри альбома (поддерживает и одиночные, и многотрековые пластинки). */
public record AlbumEntry(List<DiscTrackData> tracks) {
    public AlbumEntry {
        tracks = tracks == null ? List.of() : List.copyOf(tracks);
    }

    public static final Codec<AlbumEntry> CODEC = RecordCodecBuilder.create(i -> i.group(
        DiscTrackData.CODEC.listOf().fieldOf("tracks").forGetter(AlbumEntry::tracks)
    ).apply(i, AlbumEntry::new));

    public static final StreamCodec<RegistryFriendlyByteBuf, AlbumEntry> STREAM_CODEC =
        StreamCodec.composite(
            DiscTrackData.STREAM_CODEC.apply(ByteBufCodecs.list(50)),
            AlbumEntry::tracks,
            AlbumEntry::new
        );

    public DiscTrackData primary() {
        return tracks.isEmpty() ? null : tracks.get(0);
    }
}
