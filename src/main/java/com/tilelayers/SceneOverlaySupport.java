package com.tilelayers;

/** Audited scene integrations. UI panels, minimaps and inventory overlays are excluded. */
public final class SceneOverlaySupport
{
    private SceneOverlaySupport() { }

    public static boolean selected(String name)
    {
        if (SkillingOverlays.selected(name)) return true;
        switch (name)
        {
            case "com.TimersCA.TimersCAOverlay":
            case "com.crabstuntimer.CrabStunOverlay":
            case "com.datbear.GuardiansOfTheRiftHelperOverlay":
            case "com.starinfo.StarInfoOverlay":
            case "ca.gauntlet.module.maze.MazeOverlay":
            case "ca.gauntlet.module.boss.BossOverlay":
            case "com.duckblade.osrs.toa.features.apmeken.ApmekenBaboonIndicatorOverlay":
            case "com.duckblade.osrs.toa.features.boss.akkha.AkkhaShadowHealthOverlay":
            case "com.duckblade.osrs.toa.features.boss.kephri.swarmer.SwarmerOverlay":
            case "com.duckblade.osrs.toa.features.het.beamtimer.BeamTimerOverlay":
            case "com.duckblade.osrs.toa.features.het.pickaxe.DepositPickaxeOverlay":
            case "com.duckblade.osrs.toa.features.het.solver.HetSolverOverlay":
            case "com.duckblade.osrs.toa.features.scabaras.overlay.ScabarasOverlay":
            case "com.questhelper.overlays.QuestHelperWorldOverlay":
            case "com.questhelper.overlays.QuestHelperWorldArrowOverlay":
            case "com.questhelper.overlays.QuestHelperWorldLineOverlay":
                return true;
            default:
                return false;
        }
    }

    /** These render only labels, timer pies or floating guidance arrows. */
    public static boolean completeLabel(String name)
    {
        switch (name)
        {
            case "com.TimersCA.TimersCAOverlay":
            case "com.crabstuntimer.CrabStunOverlay":
            case "com.duckblade.osrs.toa.features.boss.akkha.AkkhaShadowHealthOverlay":
            // Swarm numbers use TextLayout outlines, not drawString.
            case "com.duckblade.osrs.toa.features.boss.kephri.swarmer.SwarmerOverlay":
            case "com.duckblade.osrs.toa.features.het.beamtimer.BeamTimerOverlay":
            case "com.questhelper.overlays.QuestHelperWorldArrowOverlay":
                return true;
            default:
                return false;
        }
    }

    /** Images in these mixed overlays are label icons; polygons/paths stay masked. */
    public static boolean iconLabels(String name)
    {
        return SkillingOverlays.selected(name)
            || name.equals("com.datbear.GuardiansOfTheRiftHelperOverlay")
            || name.equals("ca.gauntlet.module.maze.MazeOverlay")
            || name.equals("com.questhelper.overlays.QuestHelperWorldOverlay");
    }

    /** Star Info uses fillRect for both health-bar colours, and Shape for its hull. */
    public static boolean healthBarLabels(String name)
    {
        return name.equals("com.starinfo.StarInfoOverlay");
    }

    /** Scene-only drawings placed after the scene by their original plugins. */
    public static boolean needsSceneLayer(String name)
    {
        return SkillingOverlays.needsSceneLayer(name)
            || name.equals("ca.gauntlet.module.maze.MazeOverlay")
            || name.equals("ca.gauntlet.module.boss.BossOverlay");
    }
}
