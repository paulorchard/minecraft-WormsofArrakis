package com.paulorchard.islandcraft.wormsofarrakis.mixin;

import com.paulorchard.islandcraft.wormsofarrakis.client.StrikeHearing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Prompt 22: the game places the rain sound round the camera (range 16); heard from the player it would fall silent, so it moves with the listener. The drops stay round the camera. */
@Mixin(WeatherEffectRenderer.class)
public abstract class WeatherEffectRendererMixin {
    @ModifyArg(method = "tickRainParticles", index = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;playLocalSound(Lnet/minecraft/core/BlockPos;Lnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FFZ)V"))
    private BlockPos wormsofarrakis$rainSoundRoundListener(BlockPos pos) {
        return StrikeHearing.roundListener(pos, Minecraft.getInstance().gameRenderer.getMainCamera());
    }
}
