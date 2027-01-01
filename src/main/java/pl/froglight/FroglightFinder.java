package pl.froglight;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

public class FroglightFinder implements ClientModInitializer {
    private static final double CLUSTER = 48;    // frogs and magma cubes this close = one farm
    private static final double SAME_FARM = 128; // do not report the same spot twice

    private Object lastLevel;
    private int ticks;

    // walking: square spiral around the start point
    private static final int SPACING = 128; // blocks between spiral arms
    private boolean walking;
    private double targetX, targetZ, lastX, lastZ;
    private int leg, stuckChecks, walkTicks, dodge;

    // map data
    private final List<String> farms = new ArrayList<>(); // x,z,y,active
    private final List<String> path = new ArrayList<>();  // x,z

    @Override
    public void onInitializeClient() {
        load();
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
                ClientCommandManager.literal("frog")
                        .then(ClientCommandManager.literal("start").executes(ctx -> {
                            start(Minecraft.getInstance());
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("stop").executes(ctx -> {
                            stop(Minecraft.getInstance(), "zatrzymano");
                            return 1;
                        }))));
    }

    private void tick(Minecraft mc) {
        if (mc.level == null || mc.player == null) { walking = false; return; }
        if (mc.level != lastLevel) {
            if (walking) stop(mc, "zmienił się świat");
            lastLevel = mc.level;
            say(mc, "Mod działa. Na dachu Netheru wpisz /frog start");
        }
        if (walking) walk(mc);
        if (mc.level.dimension() != Level.NETHER || ++ticks % 40 != 0) return; // every 2 s
        trace(mc);

        List<Entity> frogs = new ArrayList<>();
        List<Entity> cubes = new ArrayList<>();
        List<Entity> lights = new ArrayList<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e.getType() == EntityType.FROG) frogs.add(e);
            else if (e.getType() == EntityType.MAGMA_CUBE) cubes.add(e);
            else if (e instanceof ItemEntity item && isFroglight(item.getItem())) lights.add(e);
        }

        // Froglight items lying around mean a frog ate a magma cube recently.
        for (Entity light : lights) report(mc, light.blockPosition(), true);

        for (Entity frog : frogs) {
            long near = cubes.stream().filter(c -> c.distanceTo(frog) <= CLUSTER).count();
            if (near > 0) report(mc, frog.blockPosition(), false);
        }
    }

    private static boolean isFroglight(ItemStack s) {
        return s.is(Items.OCHRE_FROGLIGHT) || s.is(Items.VERDANT_FROGLIGHT) || s.is(Items.PEARLESCENT_FROGLIGHT);
    }

    private void start(Minecraft mc) {
        if (mc.level.dimension() != Level.NETHER || mc.player.getY() < 127.5) {
            say(mc, "Stań najpierw na dachu Netheru.");
            return;
        }
        walking = true;
        leg = 0;
        stuckChecks = 0;
        walkTicks = 0;
        dodge = 0;
        lastX = targetX = mc.player.getX();
        lastZ = targetZ = mc.player.getZ();
        nextLeg();
        mc.options.pauseOnLostFocus = false; // keep walking when you switch windows
        say(mc, "Start. Zatrzymanie: /frog stop");
    }

    private void stop(Minecraft mc, String why) {
        walking = false;
        mc.options.keyUp.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyLeft.setDown(false);
        say(mc, "Stop: " + why);
    }

    private void nextLeg() {
        int length = SPACING * (leg / 2 + 1);
        switch (leg % 4) {
            case 0 -> targetX += length;
            case 1 -> targetZ += length;
            case 2 -> targetX -= length;
            default -> targetZ -= length;
        }
        leg++;
    }

    private void walk(Minecraft mc) {
        var p = mc.player;
        if (p.getY() < 127) { stop(mc, "postać spadła z dachu"); return; }
        if (p.getHealth() < 14) {
            stop(mc, "mało życia, rozłączam");
            mc.getConnection().getConnection().disconnect(Component.literal("Froglight Finder: mało życia"));
            return;
        }
        double dx = targetX - p.getX(), dz = targetZ - p.getZ();
        if (dx * dx + dz * dz < 9) { nextLeg(); return; }

        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        if (dodge > 0) { dodge--; yaw += 90; } // go around an obstacle
        p.setYRot(yaw);
        mc.options.keyUp.setDown(true); // walking without sprint uses no hunger
        mc.options.keyJump.setDown(p.horizontalCollision);

        if (++walkTicks % 100 == 0) { // every 5 s
            double mx = p.getX() - lastX, mz = p.getZ() - lastZ;
            if (mx * mx + mz * mz < 4) {
                dodge = 40 + 20 * stuckChecks;
                if (++stuckChecks >= 6) { stop(mc, "postać utknęła"); return; }
            } else {
                stuckChecks = 0;
            }
            lastX = p.getX();
            lastZ = p.getZ();
        }
    }

    private void trace(Minecraft mc) {
        String point = mc.player.getBlockX() + "," + mc.player.getBlockZ();
        if (!path.isEmpty()) {
            String[] a = path.get(path.size() - 1).split(",");
            double mx = mc.player.getBlockX() - Integer.parseInt(a[0]);
            double mz = mc.player.getBlockZ() - Integer.parseInt(a[1]);
            if (mx * mx + mz * mz < 256) return;
        }
        path.add(point);
        append("froglight-path.txt", point);
        writeMap(mc);
    }

    private void report(Minecraft mc, BlockPos pos, boolean active) {
        for (int i = 0; i < farms.size(); i++) {
            String[] f = farms.get(i).split(",");
            double mx = pos.getX() - Integer.parseInt(f[0]);
            double mz = pos.getZ() - Integer.parseInt(f[1]);
            if (mx * mx + mz * mz < SAME_FARM * SAME_FARM) {
                if (active && f[3].equals("false")) { // confirmed later by froglight items
                    farms.set(i, f[0] + "," + f[1] + "," + f[2] + ",true");
                    save();
                    writeMap(mc);
                }
                return;
            }
        }
        farms.add(pos.getX() + "," + pos.getZ() + "," + pos.getY() + "," + active);
        save();
        writeMap(mc);
        say(mc, (active ? "AKTYWNA farma" : "Prawdopodobna farma") + " @ "
                + pos.getX() + " " + pos.getY() + " " + pos.getZ());
        mc.player.playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, 1.0f, 1.0f);
    }

    private void say(Minecraft mc, String text) {
        mc.player.displayClientMessage(Component.literal("[FrogFinder] " + text), false);
    }

    private static Path file(String name) {
        return FabricLoader.getInstance().getGameDir().resolve(name);
    }

    private void load() {
        try {
            if (Files.exists(file("froglight-farms.txt"))) farms.addAll(Files.readAllLines(file("froglight-farms.txt")));
            if (Files.exists(file("froglight-path.txt"))) path.addAll(Files.readAllLines(file("froglight-path.txt")));
        } catch (IOException e) {
            System.err.println("[FrogFinder] " + e);
        }
    }

    private void save() {
        try {
            Files.write(file("froglight-farms.txt"), farms);
        } catch (IOException e) {
            System.err.println("[FrogFinder] " + e);
        }
    }

    private static void append(String name, String line) {
        try {
            Files.writeString(file(name), line + System.lineSeparator(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("[FrogFinder] " + e);
        }
    }

    // A self-refreshing HTML page with an SVG map. North is up.
    private void writeMap(Minecraft mc) {
        int px = mc.player.getBlockX(), pz = mc.player.getBlockZ();
        int minX = px, maxX = px, minZ = pz, maxZ = pz;
        List<String> all = new ArrayList<>(path);
        all.addAll(farms);
        for (String s : all) {
            String[] a = s.split(",");
            int x = Integer.parseInt(a[0]), z = Integer.parseInt(a[1]);
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
        }
        int size = Math.max(Math.max(maxX - minX, maxZ - minZ), 200);
        int pad = size / 10;
        double unit = size / 100.0;
        StringBuilder svg = new StringBuilder();
        StringBuilder list = new StringBuilder();
        svg.append("<polyline fill='none' stroke='#888' stroke-width='").append(unit / 4).append("' points='")
           .append(String.join(" ", path)).append("'/>");
        svg.append(String.format(Locale.ROOT, "<circle cx='%d' cy='%d' r='%.1f' fill='#4af'/>", px, pz, unit));
        for (String s : farms) {
            String[] f = s.split(",");
            boolean active = f[3].equals("true");
            String color = active ? "#3d3" : "#fb0";
            String label = f[0] + " " + f[2] + " " + f[1];
            svg.append(String.format(Locale.ROOT,
                    "<circle cx='%s' cy='%s' r='%.1f' fill='%s'><title>%s</title></circle>"
                    + "<text x='%s' y='%s' dx='%.1f' font-size='%.1f' fill='#fff'>%s</text>",
                    f[0], f[1], unit, color, label, f[0], f[1], unit * 1.5, unit * 2, label));
            list.append("<li style='color:").append(color).append("'>").append(label)
                .append(active ? " (aktywna)" : " (prawdopodobna)").append("</li>");
        }
        String html = "<!doctype html><meta charset='utf-8'><meta http-equiv='refresh' content='10'>"
                + "<title>Farmy Froglight</title><body style='background:#1a1010;color:#eee;font-family:sans-serif'>"
                + "<h2>Farmy Froglight (niebieski: bot)</h2><svg style='width:100%;height:75vh' viewBox='"
                + (minX - pad) + " " + (minZ - pad) + " " + (size + 3 * pad) + " " + (size + 2 * pad) + "'>"
                + svg + "</svg><ul>" + list + "</ul>";
        try {
            Files.writeString(file("froglight-map.html"), html, StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("[FrogFinder] " + e);
        }
    }
}
