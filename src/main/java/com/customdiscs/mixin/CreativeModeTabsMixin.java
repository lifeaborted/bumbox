package com.customdiscs.mixin;

import com.customdiscs.item.BukkitCreativeItems;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CreativeModeTabs.class)
abstract class CreativeModeTabsMixin {
    @Shadow private static CreativeModeTab.ItemDisplayParameters CACHED_PARAMETERS;
    @Unique private static BukkitCreativeItems.Mode customdiscs$cachedMode;

    @Inject(method = "tryRebuildTabContents", at = @At("HEAD"))
    private static void customdiscs$invalidateOnServerChange(FeatureFlagSet flags, boolean permissions,
                                                             HolderLookup.Provider lookups,
                                                             CallbackInfoReturnable<Boolean> callback) {
        var mode = BukkitCreativeItems.mode();
        if (customdiscs$cachedMode != mode) {
            customdiscs$cachedMode = mode;
            CACHED_PARAMETERS = null;
        }
    }
}
