package dev.lantern.tgbridgelinker.interactive;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.logging.Level;

public final class InteractiveRenderService {
    private final Plugin plugin;
    private volatile boolean icPresent;
    private volatile boolean icsrvPresent;
    private volatile Object resourceManager; // ICDSRA ResourceManager

    public InteractiveRenderService(Plugin plugin) {
        this.plugin = plugin;
        detect();
    }

    public void detect() {
        icPresent = Bukkit.getPluginManager().getPlugin("InteractiveChat") != null;
        icsrvPresent = Bukkit.getPluginManager().getPlugin("InteractiveChatDiscordSrvAddon") != null;
        if (icsrvPresent) {
            tryHookIcdsrAddon();
        }
        plugin.getLogger().info("InteractiveChat hook: " + icPresent + ", ICDiscordSRVAddon hook: " + icsrvPresent + ", resourceManager=" + (resourceManager != null));
    }

    public boolean isInteractiveChatPresent() { return icPresent; }
    public boolean isIcdsrAddonPresent() { return icsrvPresent && resourceManager != null; }

    private void tryHookIcdsrAddon() {
        try {
            Class<?> main = Class.forName("com.loohp.interactivechatdiscordsrvaddon.InteractiveChatDiscordSrvAddon");
            Field pluginField = main.getField("plugin");
            Object addon = pluginField.get(null);
            if (addon == null) return;
            resourceManager = getFieldValue(addon, "resourceManager");
            if (resourceManager == null) resourceManager = getFieldValue(addon, "resourcesManager");
            if (resourceManager == null) {
                Method m = findNoArg(addon.getClass(), "getResourceManager");
                if (m != null) resourceManager = m.invoke(addon);
            }
        } catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING, "Failed to hook ICDiscordSRVAddon resources: " + t.getMessage());
        }
    }

    public byte[] renderItem(Player player, ItemStack item) throws Exception {
        if (item == null) return null;
        if (isIcdsrAddonPresent()) {
            try {
                // как в Discord: подробный тултип (название, чары, лор, атрибуты); иконка - запасной вариант
                byte[] tooltip = renderTooltipViaIcdsr(player, item);
                if (tooltip != null) return tooltip;
            } catch (Throwable t) {
                plugin.getLogger().log(Level.WARNING, "ICDSR tooltip render failed, using icon: " + t, t);
            }
            try {
                byte[] out = renderItemViaIcdsr(player, item);
                if (out != null) return out;
            } catch (Throwable t) {
                plugin.getLogger().log(Level.WARNING, "ICDSR item render failed: " + t, t);
            }
        }
        return null;
    }

    public byte[] renderInventory(Player player, Inventory inventory, boolean isEnder) throws Exception {
        if (inventory == null) return null;
        if (isIcdsrAddonPresent()) {
            try {
                byte[] out = renderInventoryViaIcdsr(player, inventory, isEnder);
                if (out != null) return out;
            } catch (Throwable t) {
                plugin.getLogger().log(Level.WARNING, "ICDSR inventory render failed: " + t, t);
            }
        }
        return null;
    }

    /** Название предмета на языке ICDSRA (как в Discord), без цветовых кодов. */
    public String itemName(Player player, ItemStack item) {
        try {
            if (isIcdsrAddonPresent()) {
                Class<?> utils = Class.forName("com.loohp.interactivechatdiscordsrvaddon.utils.DiscordItemStackUtils");
                Class<?> factory = Class.forName("com.loohp.interactivechat.objectholders.ICPlayerFactory");
                Class<?> main = Class.forName("com.loohp.interactivechatdiscordsrvaddon.InteractiveChatDiscordSrvAddon");
                Object addon = main.getField("plugin").get(null);
                String language = String.valueOf(addon.getClass().getField("language").get(addon));
                Object icPlayer = factory.getMethod("getICPlayer", Player.class).invoke(null, player);
                for (Method m : utils.getMethods()) {
                    Class<?>[] p = m.getParameterTypes();
                    if (m.getName().equals("getItemNameForDiscord") && p.length == 3 && p[1].getName().endsWith("OfflineICPlayer")) {
                        Object r = m.invoke(null, item, icPlayer, language);
                        if (r != null && !String.valueOf(r).isBlank()) return org.bukkit.ChatColor.stripColor(String.valueOf(r));
                    }
                }
            }
        } catch (Throwable t) {
            plugin.getLogger().log(Level.FINE, "item name via ICDSRA failed: " + t);
        }
        if (item.hasItemMeta() && item.getItemMeta().hasDisplayName()) return org.bukkit.ChatColor.stripColor(item.getItemMeta().getDisplayName());
        String n = item.getType().name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
        return n.isEmpty() ? "item" : Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    private byte[] renderTooltipViaIcdsr(Player player, ItemStack item) throws Exception {
        Class<?> imageGen = Class.forName("com.loohp.interactivechatdiscordsrvaddon.graphics.ImageGeneration");
        Class<?> utils = Class.forName("com.loohp.interactivechatdiscordsrvaddon.utils.DiscordItemStackUtils");
        Class<?> factory = Class.forName("com.loohp.interactivechat.objectholders.ICPlayerFactory");
        Object icPlayer = factory.getMethod("getICPlayer", Player.class).invoke(null, player);

        Method getToolTip = null;
        for (Method m : utils.getMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (m.getName().equals("getToolTip") && p.length == 3 && ItemStack.class.isAssignableFrom(p[0])
                    && p[1].getName().endsWith("OfflineICPlayer") && p[2] == boolean.class) { getToolTip = m; break; }
        }
        if (getToolTip == null) throw new NoSuchMethodException("DiscordItemStackUtils.getToolTip(ItemStack, OfflineICPlayer, boolean)");
        Object toolTip = getToolTip.invoke(null, item, icPlayer, Boolean.TRUE);
        if ((Boolean) toolTip.getClass().getMethod("isHideTooltip").invoke(toolTip)) return null;
        Object components = toolTip.getClass().getMethod("getComponents").invoke(toolTip);

        Object key = null;
        try {
            Class<?> nms = Class.forName("com.loohp.interactivechatdiscordsrvaddon.nms.NMSAddon");
            Object wrapper = nms.getMethod("getInstance").invoke(null);
            for (Method m : wrapper.getClass().getMethods()) {
                if (m.getName().equals("getCustomTooltipResourceLocation") && m.getParameterCount() == 1) {
                    key = m.invoke(wrapper, item);
                    break;
                }
            }
        } catch (Throwable ignored) {
        }

        Method render = null;
        for (Method m : imageGen.getMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (m.getName().equals("getToolTipImage") && p.length == 2 && java.util.List.class.isAssignableFrom(p[0])) { render = m; break; }
        }
        if (render == null) throw new NoSuchMethodException("ImageGeneration.getToolTipImage(List, Key)");
        Object result = render.invoke(null, components, key);
        if (!(result instanceof BufferedImage img)) return null;
        BufferedImage icon = null;
        try {
            icon = iconViaIcdsr(player, item);
        } catch (Throwable ignored) {
        }
        return toPng(withIcon(upscale(img, 4), icon));
    }

    private BufferedImage iconViaIcdsr(Player player, ItemStack item) throws Exception {
        Class<?> imageGen = Class.forName("com.loohp.interactivechatdiscordsrvaddon.graphics.ImageGeneration");
        Class<?> factory = Class.forName("com.loohp.interactivechat.objectholders.ICPlayerFactory");
        Object icPlayer = factory.getMethod("getICPlayer", Player.class).invoke(null, player);
        Method target = exact(imageGen, "getItemStackImage", ItemStack.class);
        if (target == null) return null;
        Object result = target.invoke(null, buildArgs(target.getParameterTypes(), icPlayer, player, item, null));
        return result instanceof BufferedImage img ? img : null;
    }

    /** Как embed в Discord: иконка предмета сверху справа, ниже тултип. */
    private static BufferedImage withIcon(BufferedImage tooltip, BufferedImage icon) {
        if (icon == null) return tooltip;
        int pad = 16, iconSize = 96;
        BufferedImage out = new BufferedImage(tooltip.getWidth() + pad * 2,
                tooltip.getHeight() + pad * 2 + iconSize + 8, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.setColor(new java.awt.Color(0x1E1F22));
        g.fillRect(0, 0, out.getWidth(), out.getHeight());
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.drawImage(icon, out.getWidth() - pad - iconSize, pad, iconSize, iconSize, null);
        g.drawImage(tooltip, pad, pad + iconSize + 8, null);
        g.dispose();
        return out;
    }

    /** Пиксельная графика Minecraft: увеличиваем без сглаживания, иначе в Telegram картинка мелкая. */
    private static BufferedImage upscale(BufferedImage src, int k) {
        BufferedImage out = new BufferedImage(src.getWidth() * k, src.getHeight() * k, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.drawImage(src, 0, 0, out.getWidth(), out.getHeight(), null);
        g.dispose();
        return out;
    }

    private byte[] renderItemViaIcdsr(Player player, ItemStack item) throws Exception {
        Class<?> imageGen = Class.forName("com.loohp.interactivechatdiscordsrvaddon.graphics.ImageGeneration");
        Class<?> icPlayerFactory = Class.forName("com.loohp.interactivechat.objectholders.ICPlayerFactory");
        Method getICPlayer = icPlayerFactory.getMethod("getICPlayer", Player.class);
        Object icPlayer = getICPlayer.invoke(null, player);

        Method target = exact(imageGen, "getItemStackImage", ItemStack.class);
        if (target == null) throw new NoSuchMethodException("ImageGeneration.getItemStackImage(ItemStack, OfflineICPlayer)");
        Object[] args = buildArgs(target.getParameterTypes(), icPlayer, player, item, null);
        Object result = target.invoke(null, args);
        if (result instanceof BufferedImage img) return toPng(upscale(img, img.getWidth() < 128 ? 4 : 1));
        return imageResultToBytes(result);
    }

    private byte[] renderInventoryViaIcdsr(Player player, Inventory inventory, boolean isEnder) throws Exception {
        Class<?> imageGen = Class.forName("com.loohp.interactivechatdiscordsrvaddon.graphics.ImageGeneration");
        Class<?> icPlayerFactory = Class.forName("com.loohp.interactivechat.objectholders.ICPlayerFactory");
        Method getICPlayer = icPlayerFactory.getMethod("getICPlayer", Player.class);
        Object icPlayer = getICPlayer.invoke(null, player);

        Method target = exact(imageGen, isEnder ? "getInventoryImage" : "getPlayerInventoryImage", Inventory.class);
        if (target == null) throw new NoSuchMethodException("ImageGeneration." + (isEnder ? "getInventoryImage" : "getPlayerInventoryImage") + "(Inventory, OfflineICPlayer)");
        Object[] args = buildArgs(target.getParameterTypes(), icPlayer, player, null, inventory);
        Object result = target.invoke(null, args);
        return imageResultToBytes(result);
    }

    /** Перегрузка ровно с двумя параметрами: (first, OfflineICPlayer). */
    private static Method exact(Class<?> cls, String name, Class<?> first) {
        for (Method m : cls.getMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (m.getName().equals(name) && p.length == 2 && first.isAssignableFrom(p[0])
                    && p[1].getName().endsWith("OfflineICPlayer")) return m;
        }
        return null;
    }

    private Object[] buildArgs(Class<?>[] params, Object icPlayer, Player player, ItemStack item, Inventory inv) {
        Object[] args = new Object[params.length];
        for (int i = 0; i < params.length; i++) {
            Class<?> p = params[i];
            if (p.getName().contains("OfflineICPlayer") || p.getName().endsWith("ICPlayer")) args[i] = icPlayer;
            else if (Player.class.isAssignableFrom(p)) args[i] = player;
            else if (item != null && ItemStack.class.isAssignableFrom(p)) args[i] = item;
            else if (inv != null && Inventory.class.isAssignableFrom(p)) args[i] = inv;
            else if (p == boolean.class || p == Boolean.class) args[i] = Boolean.TRUE;
            else if (p == int.class || p == Integer.class) args[i] = Integer.valueOf(0);
            else if (p == long.class || p == Long.class) args[i] = Long.valueOf(0L);
            else if (p.getName().contains("Component")) args[i] = null; // title can be null
            else args[i] = null;
        }
        return args;
    }

    private byte[] imageResultToBytes(Object result) throws Exception {
        if (result == null) return null;
        if (result instanceof byte[]) return (byte[]) result;
        if (result instanceof BufferedImage) return toPng((BufferedImage) result);
        for (String name : new String[]{"getImage", "getBufferedImage", "image", "get"}) {
            Method m = findNoArg(result.getClass(), name);
            if (m != null) {
                Object inner = m.invoke(result);
                if (inner instanceof BufferedImage) return toPng((BufferedImage) inner);
                if (inner instanceof byte[]) return (byte[]) inner;
            }
        }
        if (result instanceof java.util.concurrent.Future) {
            Object inner = ((java.util.concurrent.Future<?>) result).get(10, java.util.concurrent.TimeUnit.SECONDS);
            return imageResultToBytes(inner);
        }
        return null;
    }

    private static byte[] toPng(BufferedImage img) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    public String formatPlayerInfo(Player player) {
        String name = player.getName();
        String world = player.getWorld() == null ? "?" : player.getWorld().getName();
        double hp = player.getHealth();
        int food = player.getFoodLevel();
        int level = player.getLevel();
        String gm = player.getGameMode().name().toLowerCase();
        return "<b>" + escapeHtml(name) + "</b>\n"
                + "HP: <code>" + String.format("%.1f", hp) + "</code> | Food: <code>" + food + "</code>\n"
                + "Level: <code>" + level + "</code> | GM: <code>" + escapeHtml(gm) + "</code>\n"
                + "World: <code>" + escapeHtml(world) + "</code>";
    }

    public static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static Object getFieldValue(Object obj, String name) {
        try {
            Field f = obj.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(obj);
        } catch (Throwable ignored) {
            try {
                Field f = obj.getClass().getField(name);
                return f.get(obj);
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }

    private static Method findNoArg(Class<?> cls, String name) {
        try { return cls.getMethod(name); } catch (Throwable ignored) {}
        try { Method m = cls.getDeclaredMethod(name); m.setAccessible(true); return m; } catch (Throwable ignored) {}
        return null;
    }
}
