/*
 * Copyright (c) 2021, LeikvollE
 * Copyright (c) 2018, Tomas Slusny <slusnucky@gmail.com>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.tilelayers;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.DirectColorModel;
import java.awt.image.SinglePixelPackedSampleModel;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Actor;
import net.runelite.api.BufferProvider;
import net.runelite.api.Client;
import net.runelite.api.MainBufferProvider;
import net.runelite.api.Model;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.client.callback.RenderCallbackManager;

/**
 * Clears overlay pixels covered by actors. Models are copied on the client
 * thread at the start of the frame; their silhouettes are rasterized on a
 * background thread while the scene draws, once the camera is final; the
 * overlay pass applies them for the actors the scene actually drew.
 */
@Slf4j
@Singleton
final class ActorOverlayMask
{
    private static final int CLEAR = 0, MARK = 1, IMAGE = 2;
    // Cached geometry unused for this many frames is dropped, checked every
    // EVICT_INTERVAL frames; a few emptied snapshots are kept for reuse.
    private static final int CACHE_FRAMES = 10;
    private static final int EVICT_INTERVAL = 8;
    private static final int MAX_SPARE = 8;
    private static final BooleanSupplier NEVER = () -> false;

    private final Client client;
    private final GroundItemOcclusion itemOcclusion;
    // The mask thread's own; it may still be using them after the overlay pass.
    private final ActorProjection projection = new ActorProjection();
    private final SilhouetteRasterizer rasterizer = new SilhouetteRasterizer();
    // Client thread: inline rasterization in the overlay pass.
    private final ActorProjection clientProjection = new ActorProjection();
    private final SilhouetteRasterizer clientRasterizer = new SilhouetteRasterizer();
    // Client thread, start of frame.
    private final ActorProjection cullProjection = new ActorProjection();
    private final float[] boundsX = new float[8], boundsY = new float[8], boundsZ = new float[8];

    // Actors the scene drew in the last overlay pass, after every render filter.
    private final Set<Actor> drawn = Collections.newSetFromMap(new IdentityHashMap<>());
    // Each actor's copied model, reused while its ModelKey is unchanged.
    private final Map<Actor, ActorSnapshot> cache = new IdentityHashMap<>();
    private final ArrayDeque<ActorSnapshot> spare = new ArrayDeque<>();
    private final ModelKey currentKey = new ModelKey();
    private int frameNumber;
    // This frame's actors, in capture (priority) order; entries belong to the cache.
    private ActorSnapshot[] snapshots = new ActorSnapshot[0];
    private boolean[] visible = new boolean[0];
    private int count;
    private boolean wantDepth;
    private long modelDeadline;
    private boolean budgetHitThisFrame;
    // Debug statistics since the last endStatsTick(), client thread only.
    private int statFrames, statBudgetHits, statBuilt, statReused, statLateFrames, statLateActors;
    private long statModelNanos;
    private boolean cullReady;
    private int viewLeft, viewTop, viewRight, viewBottom;
    private boolean started;
    private boolean submitted;

    private ExecutorService executor;
    private Future<?> job;
    private volatile boolean cancelled;
    private final BooleanSupplier stopRequested = () -> cancelled;
    // Published by the mask thread: snapshots below this index are finished.
    private volatile int completed;

    // Applying: target bounds, union marks for partial opacity, fallback image.
    private int[] target;
    private int targetWidth;
    private int limitLeft, limitTop, limitRight, limitBottom;
    private boolean occlusionReady;
    private byte[] marks = new byte[0];
    private BufferedImage maskImage;
    private int[] maskPixels;
    private int[] dirtyLeft = new int[0], dirtyRight = new int[0];
    private int dirtyTop, dirtyBottom;

    @Inject
    ActorOverlayMask(Client client)
    {
        this.client = client;
        this.itemOcclusion = new GroundItemOcclusion(client);
    }

    /**
     * Start of frame, client thread: retires the last frame's job and
     * snapshots, and starts the model budget in milliseconds (0 for no limit).
     */
    void beginFrame(boolean wantDepth, double modelBudgetMillis)
    {
        // An unfinished job still reads this frame's cached geometry: stop it.
        // It checks every few dozen faces, so this returns within microseconds.
        stopJob(true);
        Arrays.fill(snapshots, 0, count, null);
        count = 0;
        if (++frameNumber % EVICT_INTERVAL == 0) evictStale();
        started = false;
        submitted = false;
        cullReady = false;
        this.wantDepth = wantDepth;
        // Double spinners have no upper bound; past a second it is no limit anyway.
        modelDeadline = modelBudgetMillis > 0 && modelBudgetMillis < 1000
                ? System.nanoTime() + (long) (modelBudgetMillis * 1_000_000) : Long.MAX_VALUE;
        budgetHitThisFrame = false;
        statFrames++;
    }

    /** False once this frame's model budget is spent; lower-priority actors then wait a frame. */
    boolean hasModelTime()
    {
        if (modelDeadline == Long.MAX_VALUE || System.nanoTime() < modelDeadline) return true;
        if (!budgetHitThisFrame)
        {
            budgetHitThisFrame = true;
            statBudgetHits++;
        }
        return false;
    }

    private void evictStale()
    {
        // Despawned or long-unselected actors; their snapshots are reused.
        Iterator<ActorSnapshot> iterator = cache.values().iterator();
        while (iterator.hasNext())
        {
            ActorSnapshot snapshot = iterator.next();
            if (frameNumber - snapshot.lastUsedFrame <= CACHE_FRAMES) continue;
            iterator.remove();
            snapshot.forget();
            if (spare.size() < MAX_SPARE) spare.add(snapshot);
        }
    }

    /** Once per game tick: logs the statistics if asked, and always resets them. */
    void endStatsTick(boolean logStats)
    {
        if (logStats && statFrames > 0) log.debug("Tile Layers: {} frames, {} ms/frame in getModel, {} frames hit the model time budget,"
                        + " {} models built/frame, {} reused/frame, {} frames applied before the mask thread finished"
                        + " ({} actors left unmasked), {} cached",
                statFrames, String.format("%.3f", statModelNanos / 1e6 / statFrames), statBudgetHits,
                String.format("%.1f", (double) statBuilt / statFrames), String.format("%.1f", (double) statReused / statFrames),
                statLateFrames, statLateActors, cache.size());
        statFrames = statBudgetHits = statBuilt = statReused = statLateFrames = statLateActors = 0;
        statModelNanos = 0;
    }

    /** Start of frame, client thread: copies an actor's model if it may reach the screen. */
    void capture(Actor actor, int localZ)
    {
        // Visibility for this frame is only known after the scene draws. Skip
        // actors hidden or undrawn last frame instead of building their models;
        // a newly drawn actor is masked from the following frame.
        if (!drawn.contains(actor)) return;
        LocalPoint location = actor.getLocalLocation();
        if (location == null) return;
        WorldView world = actor.getWorldView();
        if (world == null) return;
        if (!mayBeOnScreen(actor, world, location, localZ)) return;

        // Skip getModel() when the model is known: same animation frames,
        // spot anims and appearance as the copied geometry. With Animation
        // Smoothing, the model still moves between keyframes; the copy then
        // follows it in keyframe steps.
        ActorSnapshot snapshot = cache.get(actor);
        currentKey.read(actor);
        boolean reuse = snapshot != null && snapshot.hasGeometry && snapshot.key.sameModel(currentKey);
        if (reuse) statReused++;
        else
        {
            long modelStart = System.nanoTime();
            Model model = actor.getModel();
            statModelNanos += System.nanoTime() - modelStart;
            if (model == null) return;
            if (snapshot == null)
            {
                snapshot = spare.isEmpty() ? new ActorSnapshot() : spare.poll();
                cache.put(actor, snapshot);
            }
            statBuilt++;
            if (!snapshot.copyGeometry(model)) return;
            snapshot.key.copyFrom(currentKey);
        }
        if (!wantDepth) snapshot.dropDepth();
        snapshot.place(actor, world, location.getX(), location.getY(), localZ, actor.getCurrentOrientation());
        snapshot.lastUsedFrame = frameNumber;
        if (count == snapshots.length) snapshots = Arrays.copyOf(snapshots, Math.max(16, snapshots.length * 2));
        snapshots[count++] = snapshot;
    }

    private boolean mayBeOnScreen(Actor actor, WorldView world, LocalPoint location, int localZ)
    {
        // Reject idle actors well off screen before getModel(), which can
        // rebuild their equipment and animated meshes. The camera here is the
        // previous frame's, hence the margin. Action animations, attached
        // effects and NPC-transformed players can extend much farther.
        if (actor.getAnimation() != -1 || actor.getGraphic() != -1) return true;
        if (actor instanceof Player)
        {
            PlayerComposition appearance = ((Player) actor).getPlayerComposition();
            if (appearance == null || appearance.getTransformedNpcId() != -1) return true;
        }
        int height = Math.max(actor.getModelHeight(), actor.getLogicalHeight());
        int footprint = actor.getFootprintSize();
        if (height <= 0 || footprint <= 0 || height > 4096 || footprint > 4096) return true;
        if (!cullReady)
        {
            cullProjection.beginFrame(client);
            viewLeft = client.getViewportXOffset();
            viewTop = client.getViewportYOffset();
            viewRight = viewLeft + client.getViewportWidth();
            viewBottom = viewTop + client.getViewportHeight();
            cullReady = true;
        }
        int radius = Math.max(footprint * 2, height + 128);
        int vertical = height + 128;
        for (int i = 0; i < 8; i++)
        {
            boundsX[i] = (i & 1) == 0 ? -radius : radius;
            boundsY[i] = (i & 2) == 0 ? -vertical : vertical;
            boundsZ[i] = (i & 4) == 0 ? -radius : radius;
        }
        if (!cullProjection.project(world, location.getX(), location.getY(), localZ, 0, boundsX, boundsY, boundsZ, 8)) return false;
        if (cullProjection.crossesNearPlane) return true;
        if (cullProjection.maxX == Integer.MIN_VALUE) return false;
        int marginX = (viewRight - viewLeft) / 4, marginY = (viewBottom - viewTop) / 4;
        return cullProjection.maxX >= viewLeft - marginX && cullProjection.minX < viewRight + marginX
                && cullProjection.maxY >= viewTop - marginY && cullProjection.minY < viewBottom + marginY;
    }

    /**
     * Client thread, during the scene draw: the camera is final, so rasterize
     * the top-level snapshots in the background while the scene finishes.
     */
    void cameraReady()
    {
        if (started || count == 0) return;
        started = true;
        projection.beginFrame(client);
        int left = client.getViewportXOffset(), top = client.getViewportYOffset();
        rasterizer.setClip(left, top, left + client.getViewportWidth(), top + client.getViewportHeight());

        boolean anyTopLevel = false;
        for (int i = 0; i < count && !anyTopLevel; i++) anyTopLevel = snapshots[i].topLevel;
        if (!anyTopLevel) return;
        if (executor == null)
        {
            executor = Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "Tile Layers mask");
                thread.setDaemon(true);
                return thread;
            });
        }
        final ActorSnapshot[] list = snapshots;
        final int n = count;
        final boolean depth = wantDepth;
        cancelled = false;
        completed = 0;
        try
        {
            job = executor.submit(() -> rasterizeTopLevel(list, n, depth));
            submitted = true;
        }
        catch (RejectedExecutionException e)
        {
            // Applied inline on the client thread instead.
            job = null;
        }
    }

    private void rasterizeTopLevel(ActorSnapshot[] list, int n, boolean depth)
    {
        // Priority order, publishing progress so the overlay pass can apply
        // the finished actors without waiting for the rest.
        for (int i = 0; i < n && !cancelled; i++)
        {
            ActorSnapshot snapshot = list[i];
            if (snapshot.topLevel)
            {
                projection.projectTopLevel(snapshot.x, snapshot.y, snapshot.z, snapshot.rotation,
                        snapshot.vx, snapshot.vy, snapshot.vz, snapshot.vertexCount);
                rasterizer.rasterize(snapshot, projection, depth, stopRequested);
                if (cancelled) return;
            }
            completed = i + 1;
        }
    }

    /**
     * Ends the background job: cancels it first if asked, then waits for it to
     * return. False if it failed and its output should not be used.
     */
    private boolean stopJob(boolean cancel)
    {
        if (job == null) return true;
        Future<?> pending = job;
        job = null;
        if (cancel) cancelled = true;
        try
        {
            pending.get();
            return true;
        }
        catch (InterruptedException e)
        {
            // Not re-interrupted: the Plugin Hub forbids Thread.interrupt.
            return false;
        }
        catch (ExecutionException e)
        {
            log.warn("Tile Layers mask rasterization failed", e.getCause());
            return false;
        }
        catch (CancellationException e)
        {
            return false;
        }
        finally
        {
            cancelled = false;
        }
    }

    /** Overlay pass, client thread: clears or fades overlay pixels under the drawn actors. */
    void apply(Graphics2D graphics, int opacity, RenderedActors rendered, RenderCallbackManager callbacks)
    {
        rendered.collectVisible(callbacks, drawn);
        // Without a client-thread actor draw this frame, no selected actor was drawn.
        if (!started || opacity >= 100) return;

        // Never wait for the mask thread. Apply the actors it has finished, in
        // priority order; the rest stay unmasked this frame.
        int done = count;
        if (submitted)
        {
            if (job == null || job.isDone())
            {
                if (!stopJob(false)) return;
            }
            else
            {
                done = completed;
                statLateFrames++;
            }
        }

        if (visible.length < count) visible = new boolean[snapshots.length];
        boolean any = false, anyDepth = false, inlineReady = false;
        for (int i = 0; i < count; i++)
        {
            ActorSnapshot snapshot = snapshots[i];
            visible[i] = drawn.contains(snapshot.actor);
            if (!visible[i]) continue;
            if (submitted && snapshot.topLevel)
            {
                if (i >= done)
                {
                    visible[i] = false;
                    statLateActors++;
                    continue;
                }
            }
            else
            {
                // Child world views project through a client Projection, so
                // they are rasterized here; so is everything if the job did not
                // start. These buffers are not the mask thread's.
                if (!inlineReady)
                {
                    clientProjection.beginFrame(client);
                    int left = client.getViewportXOffset(), top = client.getViewportYOffset();
                    clientRasterizer.setClip(left, top, left + client.getViewportWidth(), top + client.getViewportHeight());
                    inlineReady = true;
                }
                if (snapshot.topLevel)
                {
                    clientProjection.projectTopLevel(snapshot.x, snapshot.y, snapshot.z, snapshot.rotation,
                            snapshot.vx, snapshot.vy, snapshot.vz, snapshot.vertexCount);
                }
                else if (!clientProjection.project(snapshot.world, snapshot.x, snapshot.y, snapshot.z, snapshot.rotation,
                        snapshot.vx, snapshot.vy, snapshot.vz, snapshot.vertexCount))
                {
                    visible[i] = false;
                    continue;
                }
                clientRasterizer.rasterize(snapshot, clientProjection, wantDepth, NEVER);
            }
            any |= snapshot.runCount > 0;
            anyDepth |= snapshot.hasDepth;
        }
        if (!any) return;

        BufferProvider buffer = client.getBufferProvider();
        boolean normalCanvas = graphics.getTransform().isIdentity()
                && (graphics.getClip() == null || graphics.getClip() instanceof Rectangle);
        itemOcclusion.beginFrame(normalCanvas ? rendered : null, callbacks);
        if (anyDepth) itemOcclusion.prepare();
        occlusionReady = anyDepth && itemOcclusion.hasDepth();

        try
        {
            if (normalCanvas && bindTarget(buffer, graphics.getClip()))
            {
                if (opacity == 0) maskRuns(CLEAR);
                else
                {
                    maskRuns(MARK);
                    fadeMarked(opacity, isPremultiplied(buffer));
                }
            }
            else applyThroughImage(graphics, buffer, opacity);
        }
        finally
        {
            target = null;
        }
    }

    private boolean bindTarget(BufferProvider buffer, Shape clip)
    {
        if (!(buffer instanceof MainBufferProvider)) return false;
        java.awt.Image image = ((MainBufferProvider) buffer).getImage();
        if (!(image instanceof BufferedImage)) return false;
        BufferedImage canvas = (BufferedImage) image;
        int width = buffer.getWidth(), height = buffer.getHeight();
        if (width <= 0 || height <= 0 || canvas.getWidth() != width || canvas.getHeight() != height
                || !(canvas.getRaster().getDataBuffer() instanceof DataBufferInt)
                || !(canvas.getRaster().getSampleModel() instanceof SinglePixelPackedSampleModel)
                || ((SinglePixelPackedSampleModel) canvas.getRaster().getSampleModel()).getScanlineStride() != width
                || canvas.getRaster().getDataBuffer().getOffset() != 0
                || canvas.getRaster().getSampleModelTranslateX() != 0
                || canvas.getRaster().getSampleModelTranslateY() != 0
                || !(canvas.getColorModel() instanceof DirectColorModel)) return false;
        DirectColorModel colors = (DirectColorModel) canvas.getColorModel();
        int[] pixels = ((DataBufferInt) canvas.getRaster().getDataBuffer()).getData();
        if (pixels != buffer.getPixels() || (long) width * height > pixels.length
                || colors.getAlphaMask() != 0xff000000 || colors.getRedMask() != 0xff0000
                || colors.getGreenMask() != 0xff00 || colors.getBlueMask() != 0xff) return false;
        target = pixels;
        targetWidth = width;
        Rectangle limits = new Rectangle(0, 0, width, height);
        if (clip != null) limits = limits.intersection(clip.getBounds());
        // An empty clip leaves nothing to mask; maskRuns then skips every run.
        setLimits(limits, height);
        return true;
    }

    private static boolean isPremultiplied(BufferProvider buffer)
    {
        // RuneLite's GPU buffer remains TYPE_INT_ARGB_PRE even when its colour
        // model reports straight alpha. The GPU uses GL_ONE blending, so RGB
        // must fade along with alpha.
        BufferedImage image = (BufferedImage) ((MainBufferProvider) buffer).getImage();
        return image.getType() == BufferedImage.TYPE_INT_ARGB_PRE || image.isAlphaPremultiplied();
    }

    private void setLimits(Rectangle limits, int height)
    {
        limitLeft = limits.x;
        limitTop = limits.y;
        limitRight = limits.x + limits.width;
        limitBottom = limits.y + limits.height;
        if (dirtyLeft.length < height)
        {
            dirtyLeft = new int[height];
            dirtyRight = new int[height];
        }
        Arrays.fill(dirtyLeft, 0, height, Integer.MAX_VALUE);
        Arrays.fill(dirtyRight, 0, height, 0);
        dirtyTop = Integer.MAX_VALUE;
        dirtyBottom = 0;
    }

    private void maskRuns(int mode)
    {
        if (mode == MARK && marks.length < target.length) marks = new byte[target.length];
        for (int i = 0; i < count; i++)
        {
            if (!visible[i]) continue;
            ActorSnapshot snapshot = snapshots[i];
            int[] runs = snapshot.runs;
            float[] depths = snapshot.depths;
            boolean occlude = occlusionReady && snapshot.hasDepth;
            int depthIndex = 0;
            for (int r = 0; r < snapshot.runCount; r++)
            {
                int y = runs[r * 3], left = runs[r * 3 + 1], right = runs[r * 3 + 2];
                int first = depthIndex;
                depthIndex += right - left;
                if (y < limitTop || y >= limitBottom) continue;
                int start = Math.max(left, limitLeft), end = Math.min(right, limitRight);
                if (start >= end) continue;
                if (occlude && itemOcclusion.intersectsRow(y, start, end))
                {
                    // Keep overlays visible over ground items in front of the actor.
                    int from = start;
                    for (int x = start; x < end; x++)
                    {
                        if (!itemOcclusion.occludes(x, y, depths[first + x - left])) continue;
                        if (from < x) emit(mode, y, from, x);
                        from = x + 1;
                    }
                    if (from < end) emit(mode, y, from, end);
                }
                else emit(mode, y, start, end);
            }
        }
    }

    private void emit(int mode, int y, int left, int right)
    {
        int row = y * targetWidth;
        switch (mode)
        {
            case CLEAR:
                Arrays.fill(target, row + left, row + right, 0);
                return;
            case MARK:
                Arrays.fill(marks, row + left, row + right, (byte) 1);
                break;
            default:
                Arrays.fill(maskPixels, row + left, row + right, -1);
                break;
        }
        if (left < dirtyLeft[y]) dirtyLeft[y] = left;
        if (right > dirtyRight[y]) dirtyRight[y] = right;
        if (y < dirtyTop) dirtyTop = y;
        if (y + 1 > dirtyBottom) dirtyBottom = y + 1;
    }

    private void fadeMarked(int opacity, boolean premultiplied)
    {
        // Overlapping actors share one mark, so each pixel fades once.
        for (int y = dirtyTop; y < dirtyBottom; y++)
        {
            int end = y * targetWidth + dirtyRight[y];
            for (int i = y * targetWidth + dirtyLeft[y]; i < end; i++)
            {
                if (marks[i] == 0) continue;
                marks[i] = 0;
                int pixel = target[i];
                if (pixel == 0) continue;
                int alpha = ((pixel >>> 24) * opacity + 50) / 100;
                if (alpha == 0) target[i] = 0;
                else if (!premultiplied) target[i] = (pixel & 0xffffff) | (alpha << 24);
                else
                {
                    int red = (((pixel >>> 16) & 255) * opacity + 50) / 100;
                    int green = (((pixel >>> 8) & 255) * opacity + 50) / 100;
                    int blue = ((pixel & 255) * opacity + 50) / 100;
                    target[i] = (alpha << 24) | (red << 16) | (green << 8) | blue;
                }
            }
        }
    }

    private void applyThroughImage(Graphics2D graphics, BufferProvider buffer, int opacity)
    {
        // Transformed graphics or an unexpected buffer: draw the mask through
        // Java2D. Runs are canvas pixels, so the graphics transform applies.
        int width = buffer != null && buffer.getWidth() > 0 ? buffer.getWidth() : client.getCanvasWidth();
        int height = buffer != null && buffer.getHeight() > 0 ? buffer.getHeight() : client.getCanvasHeight();
        if (width <= 0 || height <= 0) return;
        if (maskImage == null || maskImage.getWidth() != width || maskImage.getHeight() != height)
        {
            maskImage = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            maskPixels = ((DataBufferInt) maskImage.getRaster().getDataBuffer()).getData();
        }
        target = maskPixels;
        targetWidth = width;
        setLimits(new Rectangle(0, 0, width, height), height);
        maskRuns(IMAGE);
        if (dirtyTop >= dirtyBottom) return;
        Graphics2D output = (Graphics2D) graphics.create();
        try
        {
            output.setComposite(AlphaComposite.getInstance(AlphaComposite.DST_OUT, 1f - opacity / 100f));
            output.drawImage(maskImage, 0, 0, null);
        }
        finally
        {
            output.dispose();
            for (int y = dirtyTop; y < dirtyBottom; y++)
            {
                if (dirtyLeft[y] < dirtyRight[y]) Arrays.fill(maskPixels, y * width + dirtyLeft[y], y * width + dirtyRight[y], 0);
            }
        }
    }

    /** Plugin shutdown, client thread. */
    void release()
    {
        stopJob(true);
        if (executor != null)
        {
            executor.shutdownNow();
            executor = null;
        }
        Arrays.fill(snapshots, null);
        cache.clear();
        spare.clear();
        drawn.clear();
        count = 0;
        started = submitted = false;
        rasterizer.release();
        clientRasterizer.release();
        itemOcclusion.release();
        marks = new byte[0];
        maskImage = null;
        maskPixels = null;
        target = null;
        dirtyLeft = dirtyRight = new int[0];
    }
}
