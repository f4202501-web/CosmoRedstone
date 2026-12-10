package ru.cosmo.redstone;

import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.Hopper;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;

public class CosmoRedstonePlugin extends JavaPlugin implements Listener {

    private final Map<Long, Integer> chunkUpdates = new HashMap<>();
    private final Map<Long, Long> hopperSleepUntil = new HashMap<>();
    private long lastResetTime = System.currentTimeMillis();

    private int maxUpdatesPerSecond;
    private int maxPistonPushBlocks;
    private boolean blockObserversInLagChunks;
    private boolean limitSlimeHoney;
    private boolean optimizeEmptyHoppers;
    private int emptyHopperSleepTicks;
    private int hopperCooldownTicks;
    private boolean cancelEmptyDispensers;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadSettings();
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("CosmoRedstone v1.0.0 (Redstone & Hoppers Optimizer) загружен!");
    }

    public void loadSettings() {
        reloadConfig();
        maxUpdatesPerSecond = getConfig().getInt("redstone.max-updates-per-chunk-per-second", 180);
        blockObserversInLagChunks = getConfig().getBoolean("redstone.throttle-observers-on-overload", true);

        maxPistonPushBlocks = getConfig().getInt("pistons.max-push-blocks", 12);
        limitSlimeHoney = getConfig().getBoolean("pistons.limit-slime-honey-machines", false);

        optimizeEmptyHoppers = getConfig().getBoolean("hoppers.optimize-empty-checks", true);
        emptyHopperSleepTicks = getConfig().getInt("hoppers.empty-sleep-ticks", 40);
        hopperCooldownTicks = getConfig().getInt("hoppers.transfer-cooldown-ticks", 8);

        cancelEmptyDispensers = getConfig().getBoolean("dispensers.skip-empty-triggers", true);
    }

    private long getChunkKey(Chunk chunk) {
        return ((long) chunk.getX() << 32) | (chunk.getZ() & 0xFFFFFFFFL);
    }

    private long getBlockKey(Block block) {
        return ((long) block.getX() & 0x3FFFFFFL) << 38
                | ((long) block.getZ() & 0x3FFFFFFL) << 12
                | ((long) block.getY() & 0xFFFL);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRedstone(BlockRedstoneEvent event) {
        long now = System.currentTimeMillis();
        if (now - lastResetTime >= 1000L) {
            chunkUpdates.clear();
            lastResetTime = now;
        }

        long key = getChunkKey(event.getBlock().getChunk());
        int count = chunkUpdates.getOrDefault(key, 0) + 1;
        chunkUpdates.put(key, count);

        if (count > maxUpdatesPerSecond) {
            if (blockObserversInLagChunks && event.getBlock().getType() == Material.OBSERVER) {
                event.setNewCurrent(0);
            } else if (count > maxUpdatesPerSecond * 1.5) {
                event.setNewCurrent(event.getOldCurrent());
            }
        }
    }
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHopperMove(InventoryMoveItemEvent event) {
        InventoryHolder sourceHolder = event.getSource().getHolder();
        if (!(sourceHolder instanceof Hopper hopper)) return;

        Block block = hopper.getBlock();
        long blockKey = getBlockKey(block);
        long currentTick = block.getWorld().getFullTime();

        if (optimizeEmptyHoppers) {
            Long wakeTick = hopperSleepUntil.get(blockKey);
            if (wakeTick != null && currentTick < wakeTick) {
                event.setCancelled(true);
                return;
            }
        }

        if (hopperCooldownTicks > 8) {
            hopperSleepUntil.put(blockKey, currentTick + (hopperCooldownTicks - 8));
        }

        if (optimizeEmptyHoppers && event.getSource().isEmpty()) {
            Block above = block.getRelative(BlockFace.UP);
            if (!(above.getState() instanceof Container)) {
                hopperSleepUntil.put(blockKey, currentTick + emptyHopperSleepTicks);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHopperPickup(InventoryPickupItemEvent event) {
        if (event.getInventory().getHolder() instanceof Hopper hopper) {
            hopperSleepUntil.remove(getBlockKey(hopper.getBlock()));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (event.getBlocks().size() > maxPistonPushBlocks) {
            event.setCancelled(true);
            return;
        }
        if (limitSlimeHoney) {
            int stickyCount = 0;
            for (Block b : event.getBlocks()) {
                if (b.getType() == Material.SLIME_BLOCK || b.getType() == Material.HONEY_BLOCK) {
                    stickyCount++;
                }
            }
            if (stickyCount > 4) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) {
        if (cancelEmptyDispensers && event.getItem().getType() == Material.AIR) {
            event.setCancelled(true);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!cmd.getName().equalsIgnoreCase("redstone")) return false;
        if (!sender.hasPermission("cosmoredstone.admin")) return true;

        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            loadSettings();
            hopperSleepUntil.clear();
            sender.sendMessage("§c§l[CosmoRedstone] §fНастройки редстоуна, воронок и поршней перезагружены!");
            return true;
        }

        sender.sendMessage("§c§l[CosmoRedstone v1.0.0] §fСтатистика механизмов:");
        sender.sendMessage("§7• Активных редстоун-чанков/сек: §e" + chunkUpdates.size() + " §8(лимит: " + maxUpdatesPerSecond + ")");
        sender.sendMessage("§7• Спящих пустых воронок: §a" + hopperSleepUntil.size() + " §8(экономия TPS)");
        sender.sendMessage("§7• Кулдаун воронок: §f" + hopperCooldownTicks + " тиков | §7Поршни: макс. §f" + maxPistonPushBlocks + " блоков");
        sender.sendMessage("§7Перезагрузить конфиг: §f/redstone reload");
        return true;
    }
}
