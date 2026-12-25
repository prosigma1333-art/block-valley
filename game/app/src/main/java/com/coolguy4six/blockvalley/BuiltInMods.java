package com.coolguy4six.blockvalley;

/** Examples of the mod API: Blue Ore, TNT and a Moon button. */
public class BuiltInMods implements Mod {
    public void setup(final Game g) {
        final int blue = g.addBlockFromTile("Blue Ore", 8);
        g.blocks.get(blue).glows = true;
        g.blocks.get(blue).onBreak = (x, y, z) -> g.vy = 16;
        g.addOre(blue, 40, 14);

        final int tnt = g.addBlockFromTile("TNT", 9);
        g.addRecipe("TNT", 1, "Stone", "Stone", "Planks", "Planks");
        g.blocks.get(tnt).onUse = (x, y, z) -> {
            for (int a = -3; a <= 3; a++) for (int b = -3; b <= 3; b++) for (int c = -3; c <= 3; c++)
                if (a * a + b * b + c * c <= 10 && y + b > 1) g.set(x + a, y + b, z + c, 0);
        };
        g.onNewWorld(() -> g.inventory.add(tnt, 8));
        g.addButton("Moon", () -> g.gravity = g.gravity > 10 ? 8 : 28);
    }
}
