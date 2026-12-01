package com.paulorchard.islandcraft.wormsofarrakis.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.paulorchard.islandcraft.wormsofarrakis.client.StrikeHearing;
import net.minecraft.client.Camera;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Prompt 22: only the position given to the sound listener changes; forward and up stay the camera's and the render camera is not touched. */
@Mixin(SoundEngine.class)
public abstract class SoundEngineMixin {
    @ModifyExpressionValue(method = "updateSource", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;position()Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 wormsofarrakis$listenerPosition(Vec3 original, Camera camera) {
        return StrikeHearing.listenerPosition(camera);
    }
}
