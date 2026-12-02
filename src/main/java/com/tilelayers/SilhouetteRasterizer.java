package com.tilelayers;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

/**
 * Rasterizes a projected {@link ActorSnapshot} into merged row runs. Pure
 * arithmetic on copied data: safe off the client thread, one thread at a time.
 */
final class SilhouetteRasterizer
{
    // Coordinates this far off screen only come from degenerate near-plane
    // geometry; skipping them keeps the fixed-point edge maths within a long.
    private static final int MAX_COORDINATE = 1 << 26;

    private int clipLeft, clipTop, clipRight, clipBottom;
    private int boxLeft, boxTop, boxRight, boxBottom, boxWidth;
    private byte[] covered = new byte[0];
    private float[] nearest = new float[0];
    private int[] rowLeft = new int[0], rowRight = new int[0];
    private boolean wantDepth;
    private double depthX, depthY, depthBase;
    private ActorProjection projection;
    private ActorSnapshot snapshot;
    private int depthCount;
    private final int[] face = new int[3], clippedX = new int[4], clippedY = new int[4];
    private final float[] clippedDepth = new float[4];

    /** Viewport in canvas pixels; right and bottom are exclusive. */
    void setClip(int left, int top, int right, int bottom)
    {
        clipLeft = left;
        clipTop = top;
        clipRight = right;
        clipBottom = bottom;
    }

    /**
     * Fills snapshot's runs from the vertices already projected into
     * projection. Gives up, leaving no runs, once stop reports true.
     */
    void rasterize(ActorSnapshot snapshot, ActorProjection projection, boolean wantDepth, BooleanSupplier stop)
    {
        snapshot.clearOutput();
        int left = clipLeft, top = clipTop, right = clipRight, bottom = clipBottom;
        if (!projection.crossesNearPlane)
        {
            if (projection.maxX == Integer.MIN_VALUE) return;
            // Spans end before the last vertex column/row, so these bounds hold every pixel.
            left = Math.max(left, projection.minX);
            top = Math.max(top, projection.minY);
            right = Math.min(right, projection.maxX + 1);
            bottom = Math.min(bottom, projection.maxY + 1);
        }
        if (left >= right || top >= bottom) return;

        this.snapshot = snapshot;
        this.projection = projection;
        this.wantDepth = wantDepth;
        boxLeft = left;
        boxTop = top;
        boxRight = right;
        boxBottom = bottom;
        boxWidth = right - left;
        int boxHeight = bottom - top;
        int size = boxWidth * boxHeight;
        if (covered.length < size) covered = new byte[size];
        if (wantDepth && nearest.length < size) nearest = new float[size];
        if (rowLeft.length < boxHeight)
        {
            rowLeft = new int[boxHeight];
            rowRight = new int[boxHeight];
        }
        Arrays.fill(rowLeft, 0, boxHeight, boxRight);
        Arrays.fill(rowRight, 0, boxHeight, boxLeft);

        try
        {
            ActorProjection p = projection;
            for (int i = 0; i < snapshot.faceCount; i++)
            {
                // A newer frame needs this thread's buffers: stop within a few faces.
                if ((i & 63) == 0 && stop.getAsBoolean())
                {
                    clearScratch(boxHeight);
                    return;
                }
                // Near-invisible NPC helper boxes use transparency 253.
                int faceTransparency = snapshot.hasTransparency ? snapshot.transparency[i] & 255 : 0;
                if (faceTransparency >= 253) continue;
                int a = snapshot.faceA[i], b = snapshot.faceB[i], c = snapshot.faceC[i];
                if (faceTransparency > 0 && isFlatGroundFace(snapshot.vy[a], snapshot.vy[b], snapshot.vy[c])) continue;
                if (p.depth[a] >= ActorProjection.NEAR && p.depth[b] >= ActorProjection.NEAR && p.depth[c] >= ActorProjection.NEAR)
                {
                    triangle(p.x[a], p.y[a], p.depth[a], p.x[b], p.y[b], p.depth[b], p.x[c], p.y[c], p.depth[c]);
                }
                else
                {
                    clipFace(a, b, c);
                }
            }
            emitRuns(boxHeight);
        }
        finally
        {
            this.snapshot = null;
            this.projection = null;
        }
    }

    private static boolean isFlatGroundFace(float a, float b, float c)
    {
        // Translucent, nearly horizontal faces at the feet are ground shadows.
        // Leave overlays visible over these decals without excluding solid feet
        // or raised/sloped translucent parts of the actor.
        float low = Math.min(a, Math.min(b, c));
        float high = Math.max(a, Math.max(b, c));
        return low >= -16f && high <= 16f && high - low <= 1f;
    }

    private void clipFace(int a, int b, int c)
    {
        face[0] = a; face[1] = b; face[2] = c;
        int count = 0;
        int previous = c;
        for (int current : face)
        {
            float previousZ = projection.depth[previous];
            float currentZ = projection.depth[current];
            if (!Float.isFinite(previousZ) || !Float.isFinite(currentZ)) return;
            boolean previousInside = previousZ >= ActorProjection.NEAR;
            boolean currentInside = currentZ >= ActorProjection.NEAR;
            if (previousInside != currentInside)
            {
                float t = (ActorProjection.NEAR - previousZ) / (currentZ - previousZ);
                float x = projection.cameraX[previous] + t * (projection.cameraX[current] - projection.cameraX[previous]);
                float y = projection.cameraY[previous] + t * (projection.cameraY[current] - projection.cameraY[previous]);
                clippedX[count] = projection.screenX(x, ActorProjection.NEAR);
                clippedY[count] = projection.screenY(y, ActorProjection.NEAR);
                clippedDepth[count++] = ActorProjection.NEAR;
            }
            if (currentInside)
            {
                clippedX[count] = projection.x[current];
                clippedY[count] = projection.y[current];
                clippedDepth[count++] = currentZ;
            }
            previous = current;
        }
        for (int i = 1; i + 1 < count; i++)
        {
            triangle(clippedX[0], clippedY[0], clippedDepth[0], clippedX[i], clippedY[i], clippedDepth[i],
                    clippedX[i + 1], clippedY[i + 1], clippedDepth[i + 1]);
        }
    }

    private void triangle(int ax, int ay, float az, int bx, int by, float bz, int cx, int cy, float cz)
    {
        // Back faces are culled, as in game.
        if (((long) bx - ax) * ((long) cy - ay) - ((long) by - ay) * ((long) cx - ax) >= 0) return;
        if (Math.abs(ax) > MAX_COORDINATE || Math.abs(ay) > MAX_COORDINATE || Math.abs(bx) > MAX_COORDINATE
                || Math.abs(by) > MAX_COORDINATE || Math.abs(cx) > MAX_COORDINATE || Math.abs(cy) > MAX_COORDINATE) return;
        if (Math.max(ax, Math.max(bx, cx)) < boxLeft || Math.min(ax, Math.min(bx, cx)) >= boxRight
                || Math.max(ay, Math.max(by, cy)) < boxTop || Math.min(ay, Math.min(by, cy)) >= boxBottom) return;
        if (wantDepth)
        {
            // Inverse depth is linear in screen space; sampled at pixel centres.
            double area = ((double) bx - ax) * ((double) cy - ay) - ((double) by - ay) * ((double) cx - ax);
            double qa = 1.0 / az, qb = 1.0 / bz, qc = 1.0 / cz;
            depthX = ((qb - qa) * ((double) cy - ay) - (qc - qa) * ((double) by - ay)) / area;
            depthY = (((double) bx - ax) * (qc - qa) - ((double) cx - ax) * (qb - qa)) / area;
            depthBase = qa - ax * depthX - ay * depthY;
        }

        if (ay > by) { int t = ax; ax = bx; bx = t; t = ay; ay = by; by = t; }
        if (by > cy) { int t = bx; bx = cx; cx = t; t = by; by = cy; cy = t; }
        if (ay > by) { int t = ax; ax = bx; bx = t; t = ay; ay = by; by = t; }
        if (ay == cy) return;

        // Integer polygon fills sample integer scanlines. Ten fractional bits
        // preserve Java2D's edge stepping, including its rounding at thin edges.
        long longStep = (((long) cx - ax) << 10) / ((long) cy - ay);
        long longOrigin = (long) ax << 10;
        if (ay < by)
        {
            long shortStep = (((long) bx - ax) << 10) / ((long) by - ay);
            int start = Math.max(ay, boxTop), end = Math.min(by, boxBottom);
            for (int y = start; y < end; y++)
            {
                span(y, longOrigin + (y - ay) * longStep, longOrigin + (y - ay) * shortStep);
            }
        }
        if (by < cy)
        {
            long shortStep = (((long) cx - bx) << 10) / ((long) cy - by);
            long shortOrigin = (long) bx << 10;
            int start = Math.max(by, boxTop), end = Math.min(cy, boxBottom);
            for (int y = start; y < end; y++)
            {
                span(y, longOrigin + (y - ay) * longStep, shortOrigin + (y - by) * shortStep);
            }
        }
    }

    private void span(int y, long x1, long x2)
    {
        int left = (int) ((Math.min(x1, x2) + 1023) >> 10);
        int right = (int) ((Math.max(x1, x2) + 1023) >> 10);
        left = Math.max(left, boxLeft);
        right = Math.min(right, boxRight);
        if (left >= right) return;
        int row = y - boxTop;
        int offset = row * boxWidth - boxLeft;
        if (wantDepth)
        {
            double q = depthBase + (left + 0.5) * depthX + (y + 0.5) * depthY;
            for (int x = left; x < right; x++, q += depthX)
            {
                int index = offset + x;
                covered[index] = 1;
                if (q > nearest[index]) nearest[index] = (float) q;
            }
        }
        else
        {
            Arrays.fill(covered, offset + left, offset + right, (byte) 1);
        }
        if (left < rowLeft[row]) rowLeft[row] = left;
        if (right > rowRight[row]) rowRight[row] = right;
    }

    private void emitRuns(int boxHeight)
    {
        depthCount = 0;
        for (int row = 0; row < boxHeight; row++)
        {
            int end = rowRight[row];
            if (rowLeft[row] >= end) continue;
            int offset = row * boxWidth - boxLeft;
            int x = rowLeft[row];
            while (x < end)
            {
                if (covered[offset + x] == 0)
                {
                    x++;
                    continue;
                }
                int start = x;
                // Clear the scratch while reading it, so the next actor starts empty.
                for (; x < end && covered[offset + x] != 0; x++)
                {
                    covered[offset + x] = 0;
                    if (wantDepth)
                    {
                        addDepth(nearest[offset + x]);
                        nearest[offset + x] = 0f;
                    }
                }
                addRun(row + boxTop, start, x);
            }
        }
        snapshot.hasDepth = wantDepth;
    }

    private void clearScratch(int boxHeight)
    {
        for (int row = 0; row < boxHeight; row++)
        {
            if (rowLeft[row] >= rowRight[row]) continue;
            int offset = row * boxWidth - boxLeft;
            Arrays.fill(covered, offset + rowLeft[row], offset + rowRight[row], (byte) 0);
            if (wantDepth) Arrays.fill(nearest, offset + rowLeft[row], offset + rowRight[row], 0f);
        }
    }

    private void addRun(int y, int left, int right)
    {
        int[] runs = snapshot.runs;
        int index = snapshot.runCount * 3;
        if (index + 3 > runs.length) runs = snapshot.runs = Arrays.copyOf(runs, Math.max(48, runs.length * 2));
        runs[index] = y;
        runs[index + 1] = left;
        runs[index + 2] = right;
        snapshot.runCount++;
    }

    private void addDepth(float value)
    {
        float[] depths = snapshot.depths;
        if (depthCount == depths.length) depths = snapshot.depths = Arrays.copyOf(depths, Math.max(256, depths.length * 2));
        depths[depthCount++] = value;
    }

    void release()
    {
        covered = new byte[0];
        nearest = new float[0];
        rowLeft = rowRight = new int[0];
    }
}
