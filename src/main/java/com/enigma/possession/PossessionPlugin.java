
package com.enigma.possession;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class PossessionPlugin extends JavaPlugin implements Listener {

    private final Map<UUID, PossessionSession> sessions =
            new HashMap<>();

    private final Map<UUID, UUID> mobOwners =
            new HashMap<>();

    /*
     * Player state that must be restored after a possessor reconnects.
     * A quit event may fire too late for reliable player-state changes.
     */
    private final Map<UUID, PossessionSession> pendingRestores =
            new HashMap<>();

    private NetworkInputProbe inputProbe;
    private BukkitTask controlTask;

    private static class PossessionSession {

        private final UUID mobId;
        private final boolean originalAI;
        private final Vector originalVelocity;
        private final GameMode originalGameMode;
        private final Location originalLocation;
        private final UUID originalSpectatorTarget;

        private PossessionSession(Player player, Mob mob) {
            this.mobId = mob.getUniqueId();
            this.originalAI = mob.hasAI();
            this.originalVelocity = mob.getVelocity().clone();
            this.originalGameMode = player.getGameMode();
            this.originalLocation = player.getLocation().clone();

            Entity target = player.getSpectatorTarget();

            this.originalSpectatorTarget =
                    target == null ? null : target.getUniqueId();
        }
    }

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);

        inputProbe = new NetworkInputProbe(this);

        controlTask = Bukkit.getScheduler().runTaskTimer(
                this,
                this::updatePossessionControls,
                1L,
                1L
        );

        getLogger().info("Possession enabled!");
    }

    @Override
    public void onDisable() {
        if (controlTask != null) {
            controlTask.cancel();
            controlTask = null;
        }

        if (inputProbe != null) {
            inputProbe.shutdown();
            inputProbe = null;
        }

        for (Map.Entry<UUID, PossessionSession> entry :
                new HashMap<>(sessions).entrySet()) {

            Player player = Bukkit.getPlayer(entry.getKey());

            restoreSession(
                    player,
                    entry.getValue(),
                    false
            );
        }

        sessions.clear();
        mobOwners.clear();
        pendingRestores.clear();

        getLogger().info("Possession disabled!");
    }

    public boolean isPossessing(Player player) {
        return player != null
                && sessions.containsKey(player.getUniqueId());
    }

    private void updatePossessionControls() {
        if (inputProbe == null) {
            return;
        }

        for (Map.Entry<UUID, PossessionSession> entry :
                new HashMap<>(sessions).entrySet()) {

            UUID playerId = entry.getKey();
            PossessionSession session = entry.getValue();

            Player player = Bukkit.getPlayer(playerId);

            if (player == null || !player.isOnline()) {
                continue;
            }

            Entity entity = Bukkit.getEntity(session.mobId);

            if (!(entity instanceof Mob mob)
                    || !mob.isValid()
                    || mob.isDead()) {

                release(player);

                player.sendMessage(
                        "§cThe possessed mob is no longer available."
                );

                continue;
            }

            PlayerInputState input =
                    inputProbe.getInputState(player);

            PlayerLookState lookState =
                    inputProbe.getLookState(player);

            MobMovementController.applyInput(
                    mob,
                    player,
                    input,
                    lookState
            );

            if (inputProbe.consumeAttack(player)) {
                MobAttackController.attack(mob);
            }
        }
    }

    @Override
    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(
                    "This command can only be used by a player."
            );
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
        UUID playerId = player.getUniqueId();

        if (inputProbe == null || !inputProbe.isListening(player)) {
            player.sendMessage(
                    "§eYour control input listener is not ready yet. "
                            + "Please wait a moment and try /possess again."
            );
            return true;
        }

        if (sessions.containsKey(playerId)) {
            player.sendMessage(
                    "§eYou are already possessing a mob."
            );
            return true;
        }

        RayTraceResult result = player.getWorld().rayTraceEntities(
                player.getEyeLocation(),
                player.getEyeLocation().getDirection(),
                8.0,
                0.3,
                entity -> entity instanceof Mob
                        && entity.isValid()
                        && !entity.isDead()
        );

        if (result == null
                || !(result.getHitEntity() instanceof Mob mob)) {

            player.sendMessage(
                    "§cNo mob found in your crosshair (8 blocks)."
            );

            return true;
        }

        UUID mobId = mob.getUniqueId();

        if (mobOwners.containsKey(mobId)) {
            player.sendMessage(
                    "§cThis mob is already being possessed."
            );
            return true;
        }

        PossessionSession session =
                new PossessionSession(player, mob);

        inputProbe.resetForPossession(player);

        sessions.put(playerId, session);
        mobOwners.put(mobId, playerId);

        mob.setAI(false);

        player.setGameMode(GameMode.SPECTATOR);
        player.setSpectatorTarget(mob);

        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!viewer.equals(player)) {
                viewer.hidePlayer(this, player);
            }
        }

        player.sendMessage(
                "§aPossessing: §f" + mob.getType().name()
        );

        player.sendMessage(
                "§7Your camera is now following the mob."
        );

        player.sendMessage(
                "§7Use /unpossess to return."
        );

        return true;
    }

    private void release(Player player) {
        if (player == null) {
            return;
        }

        PossessionSession session =
                sessions.remove(player.getUniqueId());

        if (session == null) {
            player.sendMessage(
                    "§eYou are not possessing anything."
            );
            return;
        }

        mobOwners.remove(session.mobId);

        restoreSession(player, session, true);
    }

    private void restoreSession(
            Player player,
            PossessionSession session,
            boolean notify
    ) {
        MobMovementController.clear(player);

        Entity entity = Bukkit.getEntity(session.mobId);

        if (entity instanceof Mob mob && mob.isValid()) {
            mob.setAI(session.originalAI);
            mob.setVelocity(session.originalVelocity);

            MobAttackController.clear(mob);
        }

        if (player == null || !player.isOnline()) {
            return;
        }

        restorePlayerState(player, session);

        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!viewer.equals(player)) {
                viewer.showPlayer(this, player);
            }
        }

        if (notify) {
            player.sendMessage("§aPossession ended.");

            player.sendMessage(
                    "§7Your original game mode and location were restored."
            );
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player joining = event.getPlayer();

        /*
         * A player who disconnected while possessing a mob may still be
         * hidden in other viewers' plugin visibility state. Explicitly show
         * the joining player to everyone before applying current sessions.
         */
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!viewer.equals(joining)) {
                viewer.showPlayer(this, joining);
            }
        }

        PossessionSession pending =
                pendingRestores.remove(joining.getUniqueId());

        if (pending != null) {
            restorePlayerState(joining, pending);
        }

        for (UUID playerId : sessions.keySet()) {
            Player possessor = Bukkit.getPlayer(playerId);

            if (possessor != null && !possessor.equals(joining)) {
                joining.hidePlayer(this, possessor);
            }
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID playerId = player.getUniqueId();

        PossessionSession session = sessions.remove(playerId);

        if (session != null) {
            mobOwners.remove(session.mobId);

            // Restore the mob immediately, but defer player state until join.
            MobMovementController.clear(player);
            Entity entity = Bukkit.getEntity(session.mobId);

            if (entity instanceof Mob mob && mob.isValid()) {
                mob.setAI(session.originalAI);
                mob.setVelocity(session.originalVelocity);
                MobAttackController.clear(mob);
            }

            // Restore immediately when the quit event still exposes an
            // online player; the pending copy is a safe reconnect fallback.
            restorePlayerState(player, session);
            pendingRestores.put(playerId, session);
        }
    }

    private void restorePlayerState(
            Player player,
            PossessionSession session
    ) {
        if (player == null || !player.isOnline()) {
            return;
        }

        player.setSpectatorTarget(null);
        player.setGameMode(session.originalGameMode);
        player.teleport(session.originalLocation);

        if (session.originalGameMode == GameMode.SPECTATOR
                && session.originalSpectatorTarget != null) {

            Entity oldTarget = Bukkit.getEntity(
                    session.originalSpectatorTarget
            );

            if (oldTarget != null && oldTarget.isValid()) {
                player.setSpectatorTarget(oldTarget);
            }
        }
    }
}
