
package com.enigma.possession;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.RayTraceResult;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class PossessionPlugin extends JavaPlugin implements Listener {

    private final Map<UUID, PossessionSession> sessions = new HashMap<>();
    private final Map<UUID, UUID> mobOwners = new HashMap<>();

    private static class PossessionSession {
        private final UUID mobId;
        private final boolean originalAI;

        private PossessionSession(UUID mobId, boolean originalAI) {
            this.mobId = mobId;
            this.originalAI = originalAI;
        }
    }

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("Possession enabled!");
    }

    @Override
    public void onDisable() {
        for (PossessionSession session : sessions.values()) {
            Entity entity = Bukkit.getEntity(session.mobId);

            if (entity instanceof Mob mob && mob.isValid()) {
                mob.setAI(session.originalAI);
            }
        }

        sessions.clear();
        mobOwners.clear();

        getLogger().info("Possession disabled!");
    }

    @Override
    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("This command can only be used by a player.");
            return true;
        }

        if (!player.hasPermission("possession.admin")) {
            player.sendMessage("§cYou don't have permission.");
            return true;
        }

        if (command.getName().equalsIgnoreCase("possess")) {
            return possess(player);
        }

        if (command.getName().equalsIgnoreCase("unpossess")) {
            release(player);
            return true;
        }

        return false;
    }

    private boolean possess(Player player) {
        if (sessions.containsKey(player.getUniqueId())) {
            player.sendMessage("§eYou are already possessing a mob.");
            return true;
        }

        RayTraceResult result = player.getWorld().rayTraceEntities(
                player.getEyeLocation(),
                player.getEyeLocation().getDirection(),
                8.0,
                0.3,
                entity -> entity instanceof Mob
        );

        if (result == null || !(result.getHitEntity() instanceof Mob mob)) {
            player.sendMessage("§cNo mob found in your crosshair (8 blocks).");
            return true;
        }

        if (mobOwners.containsKey(mob.getUniqueId())) {
            player.sendMessage("§cThis mob is already being possessed.");
            return true;
        }

        boolean originalAI = mob.hasAI();

        sessions.put(
                player.getUniqueId(),
                new PossessionSession(mob.getUniqueId(), originalAI)
        );

        mobOwners.put(mob.getUniqueId(), player.getUniqueId());

        mob.setAI(false);

        player.sendMessage("§aYou are now possessing: §f" + mob.getType().name());
        player.sendMessage("§7Use /unpossess to release it.");

        return true;
    }

    private void release(Player player) {
        PossessionSession session = sessions.remove(player.getUniqueId());

        if (session == null) {
            player.sendMessage("§eYou are not possessing anything.");
            return;
        }

        Entity entity = Bukkit.getEntity(session.mobId);

        if (entity instanceof Mob mob && mob.isValid()) {
            mob.setAI(session.originalAI);
            player.sendMessage("§aPossession ended. Mob AI restored.");
        } else {
            player.sendMessage("§ePossession ended. Mob no longer exists.");
        }

        mobOwners.remove(session.mobId);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        release(event.getPlayer());
    }
}
