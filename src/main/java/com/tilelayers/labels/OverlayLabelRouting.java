package com.tilelayers.labels;

import com.tilelayers.SceneOverlaySupport;
import com.tilelayers.OverlaySelection;
import com.tilelayers.SkillingOverlays;
import javax.inject.Inject;
import javax.inject.Singleton;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Function;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.ui.overlay.OverlayPosition;

/** Routes audited scene overlays before masking and preserves their labels afterwards. */
@Singleton
public final class OverlayLabelRouting
{
    private final OverlayManager manager;
    private final Predicate<Overlay> selected;
    private final Map<Overlay, Route> routes = new IdentityHashMap<>();
    private final ArrayList<Batch> pending = new ArrayList<>();
    private boolean running, enabled;
    private int seen;
    // Set from event threads; checked once per frame on the client thread.
    private volatile boolean stale = true;
    private final Predicate<Overlay> changed = overlay -> {
        Route route = routes.get(overlay);
        if (route != null)
        {
            seen++;
            return overlay.getLayer() != OverlayLayer.MANUAL || !supported(overlay)
                || Float.compare(route.getPriority(), route.priority()) != 0;
        }
        return wanted(overlay);
    };
    private final Overlay labels = new Overlay()
    {
        { setPosition(OverlayPosition.DYNAMIC); setLayer(OverlayLayer.ABOVE_SCENE); setPriority(Float.MAX_VALUE); }
        @Override public String getName() { return "TileLayersUnmaskedLabels"; }
        @Override public Dimension render(Graphics2D graphics)
        {
            try
            {
                // Batches only come from routes that rendered this frame.
                if (running && enabled)
                    for (Batch batch : pending) batch.text.render();
            }
            finally { clearText(); }
            return null;
        }
    };

    @Inject
    public OverlayLabelRouting(OverlayManager manager)
    {
        this(manager, overlay -> OverlaySelection.selected(overlay.getClass().getName())
            && !overlay.getClass().getName().equals("com.cornertileindicators.CornerTileIndicatorsOverlay")
            && !overlay.getClass().getName().equals("com.lootfilters.LootFiltersTileOverlay")
            && !overlay.getClass().getName().equals("com.groundmarkervariables.GroundMarkerVariablesTileOverlay"));
    }

    OverlayLabelRouting(OverlayManager manager, Predicate<Overlay> selected)
    {
        this.manager = manager;
        this.selected = selected;
    }

    public void start(boolean enabled) { running = true; configure(enabled); }

    public void configure(boolean enabled)
    {
        this.enabled = enabled;
        clearText();
        refresh();
    }

    /**
     * Overlays may have been added, removed or reconfigured. The next frame
     * rescans the overlay list once; frames in between skip the scan.
     */
    public void overlaysMayHaveChanged()
    {
        stale = true;
    }

    public void frame()
    {
        if (!running) return;
        // A skipped late pass, logout or render failure must never replay old labels.
        clearText();
        if (!stale) return;
        stale = false;
        seen = 0;
        // A removed original is no longer visited, so seen falls short and
        // refresh() releases its route.
        if (manager.anyMatch(changed) || seen != routes.size()) refresh();
    }

    private boolean wanted(Overlay overlay)
    {
        return eligible(overlay) && supported(overlay)
            && (overlay.getLayer() == OverlayLayer.ABOVE_SCENE
                || (SceneOverlaySupport.needsSceneLayer(overlay.getClass().getName())
                    && overlay.getLayer() == OverlayLayer.UNDER_WIDGETS));
    }

    private boolean eligible(Overlay overlay)
    {
        // Audited late-layer highlights need the scene pass even with labels disabled.
        return running && (enabled || SceneOverlaySupport.needsSceneLayer(overlay.getClass().getName()))
            && selected.test(overlay);
    }

    private static boolean supported(Overlay overlay)
    {
        OverlayPosition position = overlay.getPreferredPosition() == null ? overlay.getPosition() : overlay.getPreferredPosition();
        return position == OverlayPosition.DYNAMIC && overlay.getPreferredLocation() == null && overlay.getDrawHooks().isEmpty();
    }

    void refresh()
    {
        synchronized (manager)
        {
            ArrayList<Overlay> present = new ArrayList<>();
            manager.anyMatch(overlay -> { present.add(overlay); return false; });
            Iterator<Map.Entry<Overlay, Route>> iterator = routes.entrySet().iterator();
            while (iterator.hasNext())
            {
                Route route = iterator.next().getValue();
                if (!eligible(route.original) || !present.contains(route.original) || route.original.getLayer() != OverlayLayer.MANUAL
                    || !supported(route.original))
                {
                    release(route);
                    iterator.remove();
                }
                else if (Float.compare(route.getPriority(), route.priority()) != 0)
                {
                    manager.remove(route);
                    route.setPriority(route.priority());
                    manager.add(route);
                }
            }
            if (running)
                for (Overlay original : present)
                    if (wanted(original) && !routes.containsKey(original))
                    {
                        Route route = new Route(original);
                        original.setLayer(OverlayLayer.MANUAL);
                        if (manager.add(route)) routes.put(original, route);
                        else original.setLayer(route.originalLayer);
                    }
            if (!running || !enabled || routes.isEmpty()) manager.remove(labels);
            else manager.add(labels);
        }
    }

    public void stop() { running = false; clearText(); refresh(); }

    private void release(Route route)
    {
        if (route.original.getLayer() == OverlayLayer.MANUAL) route.original.setLayer(route.originalLayer);
        manager.remove(route);
    }

    private void clearText()
    {
        for (Batch batch : pending) batch.text.clear();
        pending.clear();
    }

    Dimension render(Overlay original, Graphics2D graphics, Function<Graphics2D, Dimension> draw)
    {
        if (!running || !enabled) return draw.apply(graphics);
        Batch batch = new Batch(original);
        boolean complete = false;
        try
        {
            String name = original.getClass().getName();
            boolean groundItems = name.equals("net.runelite.client.plugins.grounditems.GroundItemsOverlay");
            Dimension size = draw.apply(new DeferredTextGraphics(graphics, batch.text, groundItems,
                SceneOverlaySupport.iconLabels(name), SkillingOverlays.selected(name), SceneOverlaySupport.healthBarLabels(name)));
            complete = true;
            if (!batch.text.isEmpty()) pending.add(batch);
            return size;
        }
        finally { if (!complete) batch.text.clear(); }
    }

    private static final class Batch
    {
        final Overlay original;
        final DeferredOverlayText text = new DeferredOverlayText();
        Batch(Overlay original) { this.original = original; }
    }

    private final class Route extends Overlay
    {
        final Overlay original;
        final OverlayLayer originalLayer;
        final boolean completeLabel;

        Route(Overlay original)
        {
            this.original = original;
            originalLayer = original.getLayer();
            String name = original.getClass().getName();
            completeLabel = name.equals("com.lootfilters.LootFiltersTextOverlay")
                || name.equals("com.groundmarkervariables.GroundMarkerVariablesLabelOverlay")
                || name.equals("com.visibilityenhancer.VisibilityEnhancerLabelOverlay")
                || SceneOverlaySupport.completeLabel(name);
            setPosition(OverlayPosition.DYNAMIC); setLayer(OverlayLayer.ABOVE_SCENE);
            setPriority(priority());
        }

        @Override public String getName() { return "TileLayersLabelGraphics_" + original.getName(); }

        float priority()
        {
            // Geometry moved out of UNDER_WIDGETS must precede the standard
            // character mask even if its owner supplied a very high priority.
            // Only our delegate is capped; the owner's saved priority is intact.
            return completeLabel && enabled ? Float.MAX_VALUE : Math.min(original.getPriority(), Overlay.PRIORITY_HIGHEST);
        }

        boolean present()
        {
            // A renderer may still hold a layer snapshot from before a toggle
            // or restart. That retired delegate must not share the new route.
            // Removal of the original is detected by frame()'s rescan, not here.
            return routes.get(original) == this && eligible(original)
                && original.getLayer() == OverlayLayer.MANUAL;
        }

        @Override public Dimension render(Graphics2D graphics)
        {
            if (!present()) return null;
            // Split label overlays contain labels only. Render each one
            // once, intact, after masking so icons, timers and controls stay
            // with their text. No Graphics2D interception is needed here.
            if (completeLabel) return original.render(graphics);
            return OverlayLabelRouting.this.render(original, graphics, original::render);
        }
    }
}
