package com.tilelayers;

import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

/**
 * Tile Layers settings plus developer-only ones. The plugin provides this
 * interface only in developer mode; RuneLite's config panel lists the
 * provided interface's items, so these stay hidden otherwise. The group must
 * be repeated: the panel reads it from this interface, not its parent.
 */
@ConfigGroup("improvedtileindicators")
public interface TileLayersDeveloperConfig extends TileLayersConfig
{
	@ConfigItem(
			keyName = "debugStatistics",
			name = "Debug statistics",
			description = "Logs frame, model and mask-thread statistics once per game tick at debug level.",
			position = 100
	)
	default boolean debugStatistics() { return false; }
}
