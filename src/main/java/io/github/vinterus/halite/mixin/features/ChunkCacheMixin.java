package io.github.vinterus.halite.mixin.features;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.vinterus.halite.world.gen.TerrainPregen;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkCache;
import net.minecraft.world.chunk.ChunkSource;
import net.minecraft.world.chunk.storage.ChunkStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.File;
import java.util.Arrays;
import java.util.Map;

/** Chunk lookups for the single player world: prepared terrain, and a cache in front of the chunk map. */
@Mixin(ChunkCache.class)
public class ChunkCacheMixin implements TerrainPregen.ChunkCacheAccess {
    @Shadow private ChunkSource generator;
    @Shadow private ChunkStorage storage;
    @Shadow private World world;
    @Shadow private Chunk empty;
    @Shadow private Map chunkByPos;

    @WrapOperation(method = "loadChunk", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/ChunkSource;getChunk(II)Lnet/minecraft/world/chunk/Chunk;"))
    private Chunk halite$takePreparedTerrain(ChunkSource generator, int chunkX, int chunkZ, Operation<Chunk> original) {
        TerrainPregen pregen = TerrainPregen.active();
        if (pregen != null && generator == this.generator) {
            Chunk prepared = pregen.take(this.world, chunkX, chunkZ);
            if (prepared != null) {
                return prepared;
            }
        }
        return original.call(generator, chunkX, chunkZ);
    }

    // A small cache in front of chunkByPos, a HashMap with boxed keys that every block, light and height lookup in
    // the world goes through, mostly for the same few chunks in a row (light updates hit one chunk thousands of
    // times). Keyed by the same hash as the map; cleared whenever the map changes.
    //
    // Both belong to the game thread, but Shineko's light thread and EntityCulling's thread look chunks up too. Key and
    // chunk are written separately, so with two threads in one slot the game got a chunk from 64 blocks away and the
    // floor under the player was air for a moment. Other threads therefore skip the cache, read the map under a lock,
    // and never load a chunk: that would change the map under the game.
    @Unique private final Thread halite$owner = Thread.currentThread();
    @Unique private final Object halite$mapLock = new Object();
    @Unique private final int[] halite$keys = new int[16];
    @Unique private final Chunk[] halite$chunks = new Chunk[16];

    @Unique
    private static int halite$slot(int chunkX, int chunkZ) {
        return (chunkX & 3) | (chunkZ & 3) << 2;
    }

    /**
     * @author Halite
     * @reason the cache check has to be part of the method itself: with the other threads' path added to injected
     * handlers, the callback objects were no longer optimised away and the game thread allocated far more
     */
    @Overwrite
    public Chunk getChunk(int chunkX, int chunkZ) {
        if (Thread.currentThread() != this.halite$owner) {
            synchronized (this.halite$mapLock) {
                Chunk loaded = (Chunk) this.chunkByPos.get(ChunkPos.hashCode(chunkX, chunkZ));
                return loaded == null ? this.empty : loaded;
            }
        }
        int slot = halite$slot(chunkX, chunkZ);
        Chunk chunk = this.halite$chunks[slot];
        if (chunk != null && this.halite$keys[slot] == ChunkPos.hashCode(chunkX, chunkZ)) {
            return chunk;
        }
        chunk = (Chunk) this.chunkByPos.get(ChunkPos.hashCode(chunkX, chunkZ));
        if (chunk == null) {
            chunk = ((ChunkCache) (Object) this).loadChunk(chunkX, chunkZ);
        }
        this.halite$keys[slot] = ChunkPos.hashCode(chunkX, chunkZ);
        this.halite$chunks[slot] = chunk;
        return chunk;
    }

    @Inject(method = "isChunkLoaded", at = @At("HEAD"), cancellable = true)
    private void halite$cachedLoaded(int chunkX, int chunkZ, CallbackInfoReturnable<Boolean> cir) {
        if (Thread.currentThread() != this.halite$owner) {
            synchronized (this.halite$mapLock) {
                cir.setReturnValue(this.chunkByPos.containsKey(ChunkPos.hashCode(chunkX, chunkZ)));
            }
            return;
        }
        int slot = halite$slot(chunkX, chunkZ);
        if (this.halite$chunks[slot] != null && this.halite$keys[slot] == ChunkPos.hashCode(chunkX, chunkZ)) {
            cir.setReturnValue(true);
        }
    }

    @WrapOperation(method = "loadChunk", at = @At(value = "INVOKE",
            target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object halite$addChunk(Map<?, ?> map, Object key, Object chunk, Operation<Object> original) {
        Arrays.fill(this.halite$chunks, null);
        synchronized (this.halite$mapLock) {
            return original.call(map, key, chunk);
        }
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Ljava/util/Map;remove(Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object halite$dropChunk(Map<?, ?> map, Object key, Operation<Object> original) {
        Arrays.fill(this.halite$chunks, null);
        synchronized (this.halite$mapLock) {
            return original.call(map, key);
        }
    }

    @Override
    public ChunkSource halite$getGenerator() {
        return this.generator;
    }

    @Override
    public File halite$getRegionDir() {
        return this.storage instanceof TerrainPregen.RegionDirectory directory ? directory.halite$getRegionDir() : null;
    }
}
