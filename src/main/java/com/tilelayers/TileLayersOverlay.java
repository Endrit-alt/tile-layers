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

import java.awt.Dimension;
import java.awt.Graphics2D;
import javax.inject.Inject;

import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.client.callback.RenderCallbackManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

public class TileLayersOverlay extends Overlay {
    private final Client client;
    private final TileLayersConfig config;
    private final ActorOverlayMask actorMask;

    @Inject
    private TileLayersPlugin plugin;

    @Inject
    private RenderedActors renderedActors;

    @Inject
    private RenderCallbackManager renderCallbackManager;

    @Inject
    private TileLayersOverlay(Client client, TileLayersConfig config, ActorOverlayMask actorMask)
    {
        this.client = client;
        this.config = config;
        this.actorMask = actorMask;
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.ABOVE_SCENE);
        // Mask after selected scene overlays; OverlayMaskOrder schedules
        // exceptions afterward. Keep one pass before widgets and other UI.
        setPriority(OverlayMaskOrder.MASK_PRIORITY);
    }

    @Override
    public Dimension render(Graphics2D graphics)
    {
        NearestActors nearest = plugin.getNearestActors();
        try
        {
            final Player player = client.getLocalPlayer();
            if (player == null || player.getLocalLocation() == null || !client.isGpu()) return null;
            int opacity = Math.max(0, Math.min(100, config.overlayOpacity()));
            if (opacity == 100) return null;
            // Actors were captured at the start of the frame (see the plugin's
            // onBeforeRender) and rasterized while the scene drew. Overlapping
            // players and NPCs attenuate an overlay pixel only once.
            actorMask.apply(graphics, opacity, renderedActors, renderCallbackManager);
        }
        finally
        {
            nearest.clear();
        }
        return null;
    }

    void release()
    {
        actorMask.release();
    }
}
