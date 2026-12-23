package io.github.vinterus.halite.mixin.core;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher;
import net.minecraft.client.render.block.entity.BlockEntityRenderer;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Looking a renderer up adds the class to a plain HashMap the first time it is seen. Chunk builder threads look
 * renderers up while meshing, so without a lock the game thread can be walking that map in {@code setWorld} at the
 * same moment and crash with a ConcurrentModificationException.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public class BlockEntityRenderDispatcherMixin {
    @WrapMethod(method = "getRenderer(Ljava/lang/Class;)Lnet/minecraft/client/render/block/entity/BlockEntityRenderer;")
    private BlockEntityRenderer halite$lockLookup(Class<?> type, Operation<BlockEntityRenderer> original) {
        synchronized (this) {
            return original.call(type);
        }
    }

    @WrapMethod(method = "setWorld")
    private void halite$lockSetWorld(World world, Operation<Void> original) {
        synchronized (this) {
            original.call(world);
        }
    }
}
