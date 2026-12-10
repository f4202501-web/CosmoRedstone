package ru.cosmo.redstone;

import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.Hopper;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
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

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class CosmoRedstonePlugin extends JavaPlugin implements Listener, TabCompleter {

    private final Map<Long, Integer> chunkUpdates = new ConcurrentHashMap<>();
    private final Map<Long, Long> hopperSleepUntil = new ConcurrentHashMap<>();
    private volatile long lastResetTime = System.currentTimeMillis();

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
        if (getCommand("redstone") != null) {
            getCommand("redstone").setTabCompleter(this);
        }
        getLogger().info("CosmoRedstone v1.1.0 (Paper/Folia Ready) успешно загружен!");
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
        int count = chunkUpdates.merge(key, 1, Integer::sum);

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
            sender.sendMessage("§c§l[CosmoRedstone] §fНастройки перезагружены из config.yml!");
            return true;
        }

        if (args.length >= 3 && args[0].equalsIgnoreCase("set")) {
            String param = args[1].toLowerCase();
            String val = args[2];
            try {
                switch (param) {
                    case "limit" -> {
                        int num = Math.max(10, Integer.parseInt(val));
                        getConfig().set("redstone.max-updates-per-chunk-per-second", num);
                    }
                    case "hopper" -> {
                        int num = Math.max(8, Integer.parseInt(val));
                        getConfig().set("hoppers.transfer-cooldown-ticks", num);
                    }
                    case "sleep" -> {
                        int num = Math.max(0, Integer.parseInt(val));
                        getConfig().set("hoppers.empty-sleep-ticks", num);
                    }
                    case "piston" -> {
                        int num = Math.max(1, Integer.parseInt(val));
                        getConfig().set("pistons.max-push-blocks", num);
                    }
                    case "slime" -> {
                        boolean bool = Boolean.parseBoolean(val);
                        getConfig().set("pistons.limit-slime-honey-machines", bool);
                    }
                    default -> {
                        sender.sendMessage("§cНеизвестный параметр! Используйте: §elimit, hopper, sleep, piston, slime");
                        return true;
                    }
                }
                saveConfig();
                loadSettings();
                hopperSleepUntil.clear();
                sender.sendMessage("§c§l[CosmoRedstone] §fПараметр §e" + param + " §fустановлен на §a" + val + " §fи сохранён!");
            } catch (NumberFormatException e) {
                sender.sendMessage("§cОшибка: укажите корректное число!");
            }
            return true;
        }

        sender.sendMessage("§c§l[CosmoRedstone v1.1.0] §fСтатистика и лимиты:");
        sender.sendMessage("§7• Активных редстоун-чанков/сек: §e" + chunkUpdates.size() + " §8(лимит: " + maxUpdatesPerSecond + ")");
        sender.sendMessage("§7• Спящих пустых воронок: §a" + hopperSleepUntil.size() + " §8(сон: " + emptyHopperSleepTicks + " тиков)");
        sender.sendMessage("§7• Кулдаун воронок: §f" + hopperCooldownTicks + " тиков | §7Поршни: макс. §f" + maxPistonPushBlocks + " блоков");
        sender.sendMessage("§7Настройка: §f/redstone set <limit|hopper|sleep|piston|slime> <значение>");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (!sender.hasPermission("cosmoredstone.admin")) return Collections.emptyList();
        if (args.length == 1) {
            return List.of("set", "reload");
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("set")) {
            return List.of("limit", "hopper", "sleep", "piston", "slime");
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("set")) {
            return switch (args[1].toLowerCase()) {
                case "limit" -> List.of("120", "180", "250");
                case "hopper" -> List.of("8", "12", "16", "20");
                case "sleep" -> List.of("20", "40", "60");
                case "piston" -> List.of("12", "16", "24");
                case "slime" -> List.of("true", "false");
                default -> Collections.emptyList();
            };
        }
        return Collections.emptyList();
    }
}
