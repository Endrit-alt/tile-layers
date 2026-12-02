package com.tilelayers;

import net.runelite.api.Actor;
import net.runelite.api.Model;
import net.runelite.api.WorldView;

/**
 * One actor's model, copied on the client thread so its silhouette can be
 * rasterized elsewhere, plus that silhouette as merged row runs. Reused
 * across frames. Arrays are sized to the model, not grown geometrically.
 */
final class ActorSnapshot
{
    private static final float[] NO_FLOATS = new float[0];
    // Model formats index vertices with unsigned 16-bit values.
    private static final int MAX_VERTICES = Character.MAX_VALUE + 1;

    // Client thread only: identity for the visibility check, and the world
    // for actors that must be projected through a client Projection.
    Actor actor;
    WorldView world;

    boolean topLevel;
    int x, y, z, rotation;
    float[] vx = new float[0], vy = new float[0], vz = new float[0];
    int vertexCount;
    // Vertex indices fit in 16 bits; char halves the memory of int.
    char[] faceA = new char[0], faceB = new char[0], faceC = new char[0];
    byte[] transparency = new byte[0];
    boolean hasTransparency;
    int faceCount;

    /** The state the copied geometry was built from, and the frame it was last used. */
    final ModelKey key = new ModelKey();
    boolean hasGeometry;
    int lastUsedFrame;

    // Written by whichever thread rasterizes; read on the client thread after.
    /** Triples of row, first column, end column (exclusive), in canvas pixels. */
    int[] runs = new int[0];
    int runCount;
    /** Inverse depth of each pixel in run order, present when depth was requested. */
    float[] depths = NO_FLOATS;
    boolean hasDepth;

    /** Where this frame's actor stands; geometry is unchanged. */
    void place(Actor actor, WorldView world, int x, int y, int z, int rotation)
    {
        this.actor = actor;
        this.world = world;
        this.topLevel = world.isTopLevel();
        this.x = x;
        this.y = y;
        this.z = z;
        this.rotation = rotation;
        runCount = 0;
        hasDepth = false;
    }

    /** False, leaving no geometry, if the model cannot be stored. */
    boolean copyGeometry(Model model)
    {
        // Animated models can share client buffers that the scene draw
        // rewrites, so copy rather than keep references.
        hasGeometry = false;
        vertexCount = model.getVerticesCount();
        if (vertexCount > MAX_VERTICES) return false;
        if (resize(vx.length, vertexCount))
        {
            vx = new float[vertexCount];
            vy = new float[vertexCount];
            vz = new float[vertexCount];
        }
        System.arraycopy(model.getVerticesX(), 0, vx, 0, vertexCount);
        System.arraycopy(model.getVerticesY(), 0, vy, 0, vertexCount);
        System.arraycopy(model.getVerticesZ(), 0, vz, 0, vertexCount);

        faceCount = model.getFaceCount();
        if (resize(faceA.length, faceCount))
        {
            faceA = new char[faceCount];
            faceB = new char[faceCount];
            faceC = new char[faceCount];
        }
        int[] a = model.getFaceIndices1(), b = model.getFaceIndices2(), c = model.getFaceIndices3();
        for (int i = 0; i < faceCount; i++)
        {
            faceA[i] = (char) a[i];
            faceB[i] = (char) b[i];
            faceC[i] = (char) c[i];
        }
        byte[] alpha = model.getFaceTransparencies();
        hasTransparency = alpha != null;
        if (hasTransparency)
        {
            if (resize(transparency.length, faceCount)) transparency = new byte[faceCount];
            System.arraycopy(alpha, 0, transparency, 0, faceCount);
        }
        else if (transparency.length > 0) transparency = new byte[0];
        hasGeometry = true;
        return true;
    }

    /** Reallocate when too small, or when a much smaller model would waste most of it. */
    private static boolean resize(int capacity, int needed)
    {
        return capacity < needed || capacity > needed * 2 + 64;
    }

    /** Depth is only kept while ground items need it. */
    void dropDepth()
    {
        depths = NO_FLOATS;
    }

    void clearOutput()
    {
        runCount = 0;
        hasDepth = false;
    }

    /** Drops client references and geometry validity, for reuse by another actor. */
    void forget()
    {
        actor = null;
        world = null;
        hasGeometry = false;
        key.invalidate();
        depths = NO_FLOATS;
        runs = new int[0];
        runCount = 0;
    }
}
