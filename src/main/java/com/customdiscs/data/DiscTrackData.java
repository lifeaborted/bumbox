// src/main/java/com/customdiscs/data/DiscTrackData.java
package com.customdiscs.data;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

public record DiscTrackData(
    String sha256,
    String sourceUrl,
    String source,
    String artist,
    String title,
    int durationSec,
    int labelColor
) {
    public static final int MAX_DURATION_SEC = 900; // Лимит 15 минут

    public static final Codec<DiscTrackData> CODEC = RecordCodecBuilder.create(i -> i.group(
        Codec.STRING.fieldOf("sha256").forGetter(DiscTrackData::sha256),
        Codec.STRING.fieldOf("source_url").forGetter(DiscTrackData::sourceUrl),
        Codec.STRING.fieldOf("source").forGetter(DiscTrackData::source),
        Codec.STRING.fieldOf("artist").forGetter(DiscTrackData::artist),
        Codec.STRING.fieldOf("title").forGetter(DiscTrackData::title),
        Codec.INT.fieldOf("duration_sec").forGetter(DiscTrackData::durationSec),
        Codec.INT.fieldOf("label_color").forGetter(DiscTrackData::labelColor)
    ).apply(i, DiscTrackData::new));

    public static final StreamCodec<RegistryFriendlyByteBuf, DiscTrackData> STREAM_CODEC =
        StreamCodec.of(
            (buf, data) -> {
                ByteBufCodecs.STRING_UTF8.encode(buf, data.sha256());
                ByteBufCodecs.STRING_UTF8.encode(buf, data.sourceUrl());
                ByteBufCodecs.STRING_UTF8.encode(buf, data.source());
                ByteBufCodecs.STRING_UTF8.encode(buf, data.artist());
                ByteBufCodecs.STRING_UTF8.encode(buf, data.title());
                ByteBufCodecs.VAR_INT.encode(buf, data.durationSec());
                ByteBufCodecs.INT.encode(buf, data.labelColor());
            },
            buf -> new DiscTrackData(
                ByteBufCodecs.STRING_UTF8.decode(buf),
                ByteBufCodecs.STRING_UTF8.decode(buf),
                ByteBufCodecs.STRING_UTF8.decode(buf),
                ByteBufCodecs.STRING_UTF8.decode(buf),
                ByteBufCodecs.STRING_UTF8.decode(buf),
                ByteBufCodecs.VAR_INT.decode(buf),
                ByteBufCodecs.INT.decode(buf)
            )
        );

    public String displayName() {
        return artist.isBlank() ? title : artist + " — " + title;
    }
}
