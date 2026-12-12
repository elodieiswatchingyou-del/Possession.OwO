
package com.enigma.possession;

import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class PossessionPlugin extends JavaPlugin {

    @Override
    public void onEnable() {
        getLogger().info("Possession has been enabled!");
        getLogger().info("Running on Minecraft 1.21.1");
    }

    @Override
    public void onDisable() {
        getLogger().info("Possession has been disabled!");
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
            player.sendMessage("§cYou don't have permission to use this command.");
            return true;
        }

        if (command.getName().equalsIgnoreCase("possess")) {
            player.sendMessage("§a[Possession] Plugin is working!");
            player.sendMessage("§7Mob possession system is under development.");
            return true;
        }

        return false;
    }
}
