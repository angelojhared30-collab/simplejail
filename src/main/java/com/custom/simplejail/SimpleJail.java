package com.custom.simplejail;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.*;

public class SimpleJail extends JavaPlugin implements Listener {

    private File dataFile;
    private FileConfiguration dataConfig;
    private final Map<UUID, Long> jailedPlayers = new HashMap<>();
    private final Set<UUID> animatingPlayers = new HashSet<>();

    @Override
    public void onEnable() {
        setupDataFile();
        loadJailedPlayers();
        Bukkit.getPluginManager().registerEvents(this, this);

        Bukkit.getScheduler().runTaskTimer(this, () -> {
            long now = System.currentTimeMillis();
            List<UUID> toRelease = new ArrayList<>();

            for (Map.Entry<UUID, Long> entry : jailedPlayers.entrySet()) {
                UUID uuid = entry.getKey();
                long remainingMillis = entry.getValue() - now;

                if (remainingMillis <= 0) {
                    toRelease.add(uuid);
                } else {
                    Player p = Bukkit.getPlayer(uuid);
                    if (p != null && p.isOnline() && !animatingPlayers.contains(uuid)) {
                        String formatted = formatTime(remainingMillis / 1000L);
                        p.sendActionBar(Component.text("JAILED - Time Left: ", NamedTextColor.RED, TextDecoration.BOLD)
                                .append(Component.text(formatted, NamedTextColor.YELLOW)));
                    }
                }
            }

            for (UUID uuid : toRelease) {
                releasePlayer(uuid);
            }
        }, 20L, 20L);
    }

    @Override
    public void onDisable() {
        saveDataFile();
    }

    private void setupDataFile() {
        if (!getDataFolder().exists()) getDataFolder().mkdirs();
        dataFile = new File(getDataFolder(), "data.yml");
        if (!dataFile.exists()) {
            try { dataFile.createNewFile(); } catch (IOException e) { e.printStackTrace(); }
        }
        dataConfig = YamlConfiguration.loadConfiguration(dataFile);
    }

    private void saveDataFile() {
        try { dataConfig.save(dataFile); } catch (IOException e) { e.printStackTrace(); }
    }

    private void loadJailedPlayers() {
        if (dataConfig.getConfigurationSection("jailed") == null) return;
        for (String key : dataConfig.getConfigurationSection("jailed").getKeys(false)) {
            jailedPlayers.put(UUID.fromString(key), dataConfig.getLong("jailed." + key + ".releaseTime"));
        }
    }
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("setjail")) {
            if (!(sender instanceof Player player)) return true;
            dataConfig.set("jailLocation", player.getLocation());
            saveDataFile();
            player.sendMessage(Component.text("Jail location set!", NamedTextColor.GREEN));
            return true;
        }

        if (command.getName().equalsIgnoreCase("jail")) {
            if (args.length < 2) {
                sender.sendMessage(Component.text("Usage: /jail <player> <time: 10m, 1h, 1d> [reason]", NamedTextColor.RED));
                return true;
            }
            Location jailLoc = dataConfig.getLocation("jailLocation");
            if (jailLoc == null) {
                sender.sendMessage(Component.text("Use /setjail first!", NamedTextColor.RED));
                return true;
            }
            Player target = Bukkit.getPlayer(args[0]);
            if (target == null) {
                sender.sendMessage(Component.text("Player not found.", NamedTextColor.RED));
                return true;
            }
            if (animatingPlayers.contains(target.getUniqueId())) return true;

            long durationMillis = parseDuration(args[1]);
            if (durationMillis <= 0) {
                sender.sendMessage(Component.text("Invalid time! Use 30s, 10m, 2h, or 1d.", NamedTextColor.RED));
                return true;
            }

            String reason = args.length >= 3 ? String.join(" ", Arrays.copyOfRange(args, 2, args.length)) : "No reason specified";
            long releaseTime = System.currentTimeMillis() + durationMillis;

            if (!jailedPlayers.containsKey(target.getUniqueId())) {
                dataConfig.set("jailed." + target.getUniqueId() + ".prevLocation", target.getLocation());
            }
            dataConfig.set("jailed." + target.getUniqueId() + ".releaseTime", releaseTime);
            saveDataFile();

            jailedPlayers.put(target.getUniqueId(), releaseTime);
            Bukkit.broadcast(Component.text(target.getName() + " was jailed for " + args[1] + " (" + reason + ")", NamedTextColor.GOLD));
            playJailAnimation(target, jailLoc, args[1], reason);
            return true;
        }

        if (command.getName().equalsIgnoreCase("unjail")) {
            if (args.length < 1) return true;
            Player target = Bukkit.getPlayer(args[0]);
            if (target == null || !jailedPlayers.containsKey(target.getUniqueId())) {
                sender.sendMessage(Component.text("That player is not jailed.", NamedTextColor.RED));
                return true;
            }
            releasePlayer(target.getUniqueId());
            sender.sendMessage(Component.text("Unjailed " + target.getName() + ".", NamedTextColor.GREEN));
            return true;
        }
        return false;
    }
    private void playJailAnimation(Player target, Location jailLoc, String timeStr, String reason) {
        UUID uuid = target.getUniqueId();
        animatingPlayers.add(uuid);
        target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 70, 255, false, false));

        target.showTitle(Title.title(
                Component.text("JAILED!", NamedTextColor.DARK_RED, TextDecoration.BOLD),
                Component.text("Duration: " + timeStr + " - " + reason, NamedTextColor.GRAY),
                Title.Times.times(Duration.ofMillis(250), Duration.ofSeconds(2), Duration.ofMillis(500))
        ));

        Location origin = target.getLocation().clone();

        new BukkitRunnable() {
            int ticks = 0;
            final int maxTicks = 60;

            @Override
            public void run() {
                if (!target.isOnline()) {
                    animatingPlayers.remove(uuid);
                    cancel();
                    return;
                }

                Location current = origin.clone().add(0, (ticks / (double) maxTicks) * 1.2, 0);
                current.setYaw(origin.getYaw() + (ticks * 12f));
                target.teleport(current);

                World world = current.getWorld();
                double height = (ticks / (double) maxTicks) * 2.5;

                for (int arm = 0; arm < 2; arm++) {
                    double angle = (ticks * 0.35) + (arm * Math.PI);
                    Location particleLoc = origin.clone().add(Math.cos(angle) * 1.3, height, Math.sin(angle) * 1.3);
                    world.spawnParticle(Particle.SOUL_FIRE_FLAME, particleLoc, 2, 0.02, 0.02, 0.02, 0.01);
                    world.spawnParticle(Particle.LARGE_SMOKE, particleLoc, 1, 0.05, 0.05, 0.05, 0.01);
                }

                if (ticks == 0 || ticks == 20 || ticks == 40) {
                    world.playSound(current, Sound.ENTITY_WARDEN_HEARTBEAT, 1.5f, 0.8f + (ticks * 0.01f));
                    world.playSound(current, Sound.BLOCK_IRON_DOOR_CLOSE, 1.2f, 0.6f);
                }

                if (ticks >= maxTicks) {
                    world.strikeLightningEffect(origin);
                    world.spawnParticle(Particle.EXPLOSION_EMITTER, origin.clone().add(0, 1, 0), 1);
                    world.playSound(origin, Sound.BLOCK_ANVIL_LAND, 1.0f, 0.5f);

                    target.teleport(jailLoc);
                    jailLoc.getWorld().playSound(jailLoc, Sound.ENTITY_ENDERMAN_TELEPORT, 1.2f, 0.7f);
                    jailLoc.getWorld().spawnParticle(Particle.SOUL, jailLoc.clone().add(0, 1, 0), 30, 0.5, 0.8, 0.5, 0.05);

                    target.sendMessage(Component.text("You have been jailed for " + timeStr + ". Reason: " + reason, NamedTextColor.RED));
                    animatingPlayers.remove(uuid);
                    cancel();
                    return;
                }
                ticks += 2;
            }
        }.runTaskTimer(this, 0L, 2L);
    }

    private void releasePlayer(UUID uuid) {
        jailedPlayers.remove(uuid);
        animatingPlayers.remove(uuid);
        Location prevLoc = dataConfig.getLocation("jailed." + uuid + ".prevLocation");
        dataConfig.set("jailed." + uuid, null);
        saveDataFile();

        Player player = Bukkit.getPlayer(uuid);
        if (player != null && player.isOnline()) {
            player.teleport(prevLoc != null ? prevLoc : Bukkit.getWorlds().get(0).getSpawnLocation());
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f);
            player.sendMessage(Component.text("You have been released from jail!", NamedTextColor.GREEN));
        }
    }

    private String formatTime(long totalSeconds) {
        long h = totalSeconds / 3600, m = (totalSeconds % 3600) / 60, s = totalSeconds % 60;
        return h > 0 ? String.format("%02d:%02d:%02d", h, m, s) : String.format("%02d:%02d", m, s);
    }

    private long parseDuration(String input) {
        try {
            char unit = Character.toLowerCase(input.charAt(input.length() - 1));
            long amount = Long.parseLong(input.substring(0, input.length() - 1));
            return switch (unit) {
                case 's' -> amount * 1000L;
                case 'm' -> amount * 60_000L;
                case 'h' -> amount * 3_600_000L;
                case 'd' -> amount * 86_400_000L;
                default -> -1;
            };
        } catch (Exception e) { return -1; }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) { if (animatingPlayers.contains(e.getPlayer().getUniqueId())) e.setCancelled(true); }

    @EventHandler
    public void onCmd(PlayerCommandPreprocessEvent e) {
        if (jailedPlayers.containsKey(e.getPlayer().getUniqueId())) {
            e.setCancelled(true);
            long rem = (jailedPlayers.get(e.getPlayer().getUniqueId()) - System.currentTimeMillis()) / 1000L;
            e.getPlayer().sendMessage(Component.text("You cannot use commands while jailed! Time left: " + Math.max(rem, 1) + "s", NamedTextColor.RED));
        }
    }

    @EventHandler
    public void onBreak(BlockBreakEvent e) { if (jailedPlayers.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true); }

    @EventHandler
    public void onPlace(BlockPlaceEvent e) { if (jailedPlayers.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true); }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (jailedPlayers.containsKey(p.getUniqueId())) {
            if (System.currentTimeMillis() >= jailedPlayers.get(p.getUniqueId())) releasePlayer(p.getUniqueId());
            else {
                Location jailLoc = dataConfig.getLocation("jailLocation");
                if (jailLoc != null) p.teleport(jailLoc);
            }
        }
    }
}
