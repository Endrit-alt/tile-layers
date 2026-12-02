package com.tilelayers;

import java.util.Arrays;
import net.runelite.api.Actor;
import net.runelite.api.ActorSpotAnim;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;

/**
 * The actor state that {@code Actor.getModel()} depends on, so an unchanged
 * key means the copied geometry is still that actor's model. Position and
 * rotation are not part of it: they are applied when projecting. With
 * Animation Smoothing on, the model also moves between keyframes, which the
 * API does not expose; the key then changes only at keyframes.
 */
final class ModelKey
{
    private boolean known;
    private int animation, animationFrame, pose, poseFrame;
    private int spotCount;
    private int[] spots = new int[0];
    // NPCs: definition and per-instance overrides, compared by identity.
    private Object composition, overrides;
    // Players: appearance.
    private int gender, transformedNpc;
    private int[] equipment = new int[0], colors = new int[0];
    private int equipmentCount, colorCount;

    /** Client thread. */
    void read(Actor actor)
    {
        animation = actor.getAnimation();
        animationFrame = animation == -1 ? 0 : actor.getAnimationFrame();
        pose = actor.getPoseAnimation();
        poseFrame = pose == -1 ? 0 : actor.getPoseAnimationFrame();

        spotCount = 0;
        for (ActorSpotAnim spot : actor.getSpotAnims())
        {
            int index = spotCount * 3;
            if (index + 3 > spots.length) spots = Arrays.copyOf(spots, Math.max(6, spots.length * 2));
            spots[index] = spot.getId();
            spots[index + 1] = spot.getFrame();
            spots[index + 2] = spot.getHeight();
            spotCount++;
        }

        composition = overrides = null;
        gender = transformedNpc = -1;
        equipmentCount = colorCount = 0;
        known = true;
        if (actor instanceof NPC)
        {
            NPC npc = (NPC) actor;
            composition = npc.getTransformedComposition();
            overrides = npc.getModelOverrides();
            known = composition != null;
        }
        else if (actor instanceof Player)
        {
            PlayerComposition appearance = ((Player) actor).getPlayerComposition();
            if (appearance == null)
            {
                known = false;
                return;
            }
            gender = appearance.getGender();
            transformedNpc = appearance.getTransformedNpcId();
            int[] items = appearance.getEquipmentIds();
            int[] bodyColors = appearance.getColors();
            equipmentCount = items == null ? 0 : items.length;
            colorCount = bodyColors == null ? 0 : bodyColors.length;
            if (equipment.length < equipmentCount) equipment = new int[equipmentCount];
            if (colors.length < colorCount) colors = new int[colorCount];
            if (equipmentCount > 0) System.arraycopy(items, 0, equipment, 0, equipmentCount);
            if (colorCount > 0) System.arraycopy(bodyColors, 0, colors, 0, colorCount);
        }
    }

    boolean sameModel(ModelKey other)
    {
        return known && other.known
                && animation == other.animation && animationFrame == other.animationFrame
                && pose == other.pose && poseFrame == other.poseFrame
                && spotCount == other.spotCount && rangeEquals(spots, other.spots, spotCount * 3)
                && composition == other.composition && overrides == other.overrides
                && gender == other.gender && transformedNpc == other.transformedNpc
                && equipmentCount == other.equipmentCount && rangeEquals(equipment, other.equipment, equipmentCount)
                && colorCount == other.colorCount && rangeEquals(colors, other.colors, colorCount);
    }

    void copyFrom(ModelKey other)
    {
        known = other.known;
        animation = other.animation;
        animationFrame = other.animationFrame;
        pose = other.pose;
        poseFrame = other.poseFrame;
        spotCount = other.spotCount;
        if (spots.length < spotCount * 3) spots = new int[other.spots.length];
        System.arraycopy(other.spots, 0, spots, 0, spotCount * 3);
        composition = other.composition;
        overrides = other.overrides;
        gender = other.gender;
        transformedNpc = other.transformedNpc;
        equipmentCount = other.equipmentCount;
        colorCount = other.colorCount;
        if (equipment.length < equipmentCount) equipment = new int[equipmentCount];
        if (colors.length < colorCount) colors = new int[colorCount];
        System.arraycopy(other.equipment, 0, equipment, 0, equipmentCount);
        System.arraycopy(other.colors, 0, colors, 0, colorCount);
    }

    void invalidate()
    {
        known = false;
        composition = overrides = null;
    }

    private static boolean rangeEquals(int[] a, int[] b, int length)
    {
        for (int i = 0; i < length; i++) if (a[i] != b[i]) return false;
        return true;
    }
}
