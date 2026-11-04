package com.tilelayers;

/** Audited built-in and optional skilling scene overlays; no plugin dependencies are required. */
public final class SkillingOverlays
{
    private SkillingOverlays() { }

    public static boolean selected(String name)
    {
        switch (name)
        {
            case "net.runelite.client.plugins.fishing.FishingSpotOverlay":
            case "net.runelite.client.plugins.driftnet.DriftNetOverlay":
            case "net.runelite.client.plugins.woodcutting.WoodcuttingSceneOverlay":
            case "net.runelite.client.plugins.mining.MiningRocksOverlay":
            case "net.runelite.client.plugins.motherlode.MotherlodeSceneOverlay":
            case "net.runelite.client.plugins.blastmine.BlastMineRockOverlay":
            case "net.runelite.client.plugins.blastfurnace.BlastFurnaceClickBoxOverlay":
            case "net.runelite.client.plugins.hunter.TrapOverlay":
            case "net.runelite.client.plugins.herbiboars.HerbiboarOverlay":
            case "net.runelite.client.plugins.implings.ImplingsOverlay":
            case "net.runelite.client.plugins.tithefarm.TitheFarmPlantOverlay":
            case "net.runelite.client.plugins.runecraft.AbyssOverlay":
            case "net.runelite.client.plugins.pyramidplunder.PyramidPlunderOverlay":
            case "net.runelite.client.plugins.zalcano.ZalcanoOverlay":
            case "net.runelite.client.plugins.mta.MTASceneOverlay":
            case "net.runelite.client.plugins.kourendlibrary.KourendLibraryOverlay":
            case "net.runelite.client.plugins.tearsofguthix.TearsOfGuthixOverlay":
            case "net.runelite.client.plugins.poh.BurnerOverlay":
            case "xyz.oelderoth.runelite.forestry.ForceSpawnOverlay":
            case "com.bloodwood.BloodwoodSceneOverlay":
            // Sailing has scene overlays named Helper/Tracker as well as Overlay.
            // Keep its panels, inventory labels and world-map markers out of this list.
            case "com.duckblade.osrs.sailing.features.barracudatrials.JubblyJiveHelper":
            case "com.duckblade.osrs.sailing.features.barracudatrials.LostCargoHighlighter":
            case "com.duckblade.osrs.sailing.features.barracudatrials.TemporTantrumHelper":
            case "com.duckblade.osrs.sailing.features.charting.CurrentDuckTaskTracker":
            case "com.duckblade.osrs.sailing.features.charting.SeaChartOverlay":
            case "com.duckblade.osrs.sailing.features.charting.WeatherTaskTracker":
            case "com.duckblade.osrs.sailing.features.courier.CourierTaskLedgerOverlay":
            case "com.duckblade.osrs.sailing.features.facilities.CargoHoldTracker":
            case "com.duckblade.osrs.sailing.features.facilities.CrystalExtractorHighlight":
            case "com.duckblade.osrs.sailing.features.facilities.LuffOverlay":
            case "com.duckblade.osrs.sailing.features.navigation.LightningCloudsOverlay":
            case "com.duckblade.osrs.sailing.features.navigation.NavigationOverlay":
            case "com.duckblade.osrs.sailing.features.navigation.RapidsOverlay":
            case "com.duckblade.osrs.sailing.features.navigation.TrueTileIndicator":
            case "com.duckblade.osrs.sailing.features.salvaging.SalvagingHighlight":
                return true;
            default:
                return false;
        }
    }

    /** This scene-only overlay uses UNDER_WIDGETS by default, after our masks. */
    public static boolean needsSceneLayer(String name)
    {
        return name.equals("net.runelite.client.plugins.blastfurnace.BlastFurnaceClickBoxOverlay");
    }
}
