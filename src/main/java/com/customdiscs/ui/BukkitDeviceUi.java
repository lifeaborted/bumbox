package com.customdiscs.ui;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.item.BukkitCreativeItems;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import com.customdiscs.audio.BukkitRecordingClient;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;

import java.util.UUID;

public final class BukkitDeviceUi {
    public static final String TITLE_PREFIX = "Custom Discs UI · ";
    public static final byte PLAY = 0, PREV = 1, NEXT = 2, STOP = 3, SHUFFLE = 4, REPEAT = 5;
    public static final byte RECORD = 6, APPEND = 7, COVER = 8, CLEAR = 9, SELECT = 10;
    private static final byte BROADCAST = 11;
    private static ChestMenu transport;
    private static AbstractContainerMenu layout;

    private BukkitDeviceUi() {}

    public static void register() {
        PayloadTypeRegistry.playC2S().register(Control.TYPE, Control.CODEC);
    }

    public static boolean supported() {
        return ClientPlayNetworking.canSend(Control.TYPE);
    }

    public static void bind(AbstractContainerMenu menu, ChestMenu chest) {
        layout = menu;
        transport = chest;
    }

    public static void clear() {
        layout = null;
        transport = null;
    }

    public static boolean active(AbstractContainerMenu menu) {
        var player = Minecraft.getInstance().player;
        return layout == menu && player != null && player.containerMenu == transport;
    }

    public static void sync(AbstractContainerMenu menu) {
        if (!active(menu)) return;
        for (int i = 0; i < 2; i++) {
            menu.getSlot(i).set(transport.getSlot(i).getItem());
        }
        menu.setCarried(transport.getCarried());
    }

    public static boolean click(AbstractContainerMenu menu, int slot, int button, ClickType type) {
        if (!active(menu)) return false;
        Minecraft client = Minecraft.getInstance();
        client.gameMode.handleInventoryMouseClick(transport.containerId, slot >= 2 ? slot + 25 : slot,
            button, type, client.player);
        sync(menu);
        return true;
    }

    public static CompoundTag state(AbstractContainerMenu menu) {
        return active(menu) ? BukkitCreativeItems.tags(transport.getSlot(26).getItem()) : new CompoundTag();
    }

    public static boolean send(AbstractContainerMenu menu, byte action) {
        return send(menu, action, 0);
    }

    public static boolean send(AbstractContainerMenu menu, byte action, int argument) {
        if (!active(menu)) return false;
        CompoundTag state = state(menu);
        if (state.contains("customdiscs:panel_most") && supported()) {
            ClientPlayNetworking.send(new Control(new UUID(state.getLong("customdiscs:panel_most"),
                state.getLong("customdiscs:panel_least")), action, argument));
        }
        return true;
    }

    static EditBox antennaInput(Font font, int x, int y, int width) {
        var input = new EditBox(font, x, y, width, 16, Component.literal("Аудиофайл для эфира"));
        input.setMaxLength(1024);
        input.setHint(Component.literal("Путь к MP3, AAC или M4A"));
        return input;
    }

    static Button antennaButton(AbstractContainerMenu menu, EditBox input, int x, int y, int width) {
        return Button.builder(Component.literal("В эфир"), button -> {
            String path = input.getValue().strip();
            if (path.isEmpty() || BukkitRecordingClient.busy()
                || !state(menu).contains("customdiscs:panel_most")) return;
            if (BukkitRecordingClient.prepare(path, status -> {
                var player = Minecraft.getInstance().player;
                if (player != null) player.displayClientMessage(Component.literal(status), false);
            }) != 0) {
                send(menu, BROADCAST);
            }
        }).bounds(x, y, width, 16).build();
    }

    private record Control(UUID token, byte action, int argument) implements CustomPacketPayload {
        static final Type<Control> TYPE = new Type<>(CustomDiscsMod.id("bukkit_panel_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, Control> CODEC = StreamCodec.of(
            (buf, packet) -> {
                buf.writeUUID(packet.token);
                buf.writeByte(packet.action);
                buf.writeByte(packet.argument);
            }, buf -> new Control(buf.readUUID(), buf.readByte(), buf.readUnsignedByte()));

        @Override public Type<Control> type() { return TYPE; }
    }
}
