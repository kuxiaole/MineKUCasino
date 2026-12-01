package com.minevegascasino.plugin;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/**
 * 积分商店的配置（{@code plugins/MineKUCasino/shop.yml}）。
 *
 * <p>商品有两种发货方式：</p>
 * <ul>
 *   <li><b>自定义物品</b> —— 管理员在游戏里拿着东西点一下就存进 {@code item} 段，
 *       是物品的完整序列化数据（CraftEngine / MythicMobs / 带 NBT 的普通物品都能存），
 *       发放时原样还原，不看 ID 也不靠命令；</li>
 *   <li><b>普通物品 / 命令</b> —— 老写法 {@code give} + {@code give-amount}，
 *       以及 {@code commands}（给点券这类没法塞背包的东西）。</li>
 * </ul>
 *
 * <p>配置读取写错不会让插件崩，只会让界面空掉，所以解析时把问题都收集到
 * {@link #warnings()}，启动日志里逐条打出来。</p>
 */
public final class Shop {

    /** 界面里最多摆几个商品（54 格布局里商品区就这么多）。 */
    public static final int MAX_ITEMS = 21;

    /** 价格上限，和积分表的上限对齐，防止手滑多敲两个零。 */
    public static final long MAX_COST = 100_000_000L;

    /** 写盘时的文件头（重新生成文件时贴回去，注释不会丢在编辑后）。 */
    private static final String HEADER = String.join("\n",
            "# 积分兑换商店",
            "#",
            "# 推荐用游戏内界面改：/slot shop edit",
            "#   光标上拿着物品点空位 = 上架（物品原样保存，CraftEngine 之类的自定义物品也行）",
            "#   点已有商品 = 改价格 / 名字 / 说明 / 数量 / 发货命令 / 排序 / 删除",
            "#",
            "# 手改也可以，改完 /slot admin reload 生效：",
            "#   cost        需要多少积分（必须大于 0）",
            "#   item        自定义物品原件（界面写入的序列化数据，别手改）",
            "#   icon        图标材质（自定义物品自动用物品本身，忽略这一项）",
            "#   amount      图标显示数量（省略则用发放数量）",
            "#   name        显示名；留空则用物品自带的名字",
            "#   lore        说明文字",
            "#   give        普通物品（没有 item 时才用）",
            "#   give-amount 给几个（默认 1）",
            "#   commands    额外执行的控制台命令，{player} 会替换成玩家名",
            "#",
            "# 界面最多摆 21 个商品，多出来的不会显示。");

    public static final class Item {
        public String id;
        public long cost;
        public Material icon;
        public int iconAmount;
        /** 显示名；空串表示用物品自带的名字。 */
        public String name;
        public List<String> lore;
        /** 普通物品发放（没有 stack 时才用）。 */
        public Material give;
        public int giveAmount;
        public List<String> commands;
        /** 自定义物品原件；null 表示这是按材质发放的老式商品。 */
        public ItemStack stack;

        Item(String id, long cost, Material icon, int iconAmount, String name, List<String> lore,
             Material give, int giveAmount, List<String> commands, ItemStack stack) {
            this.id = id;
            this.cost = cost;
            this.icon = icon;
            this.iconAmount = iconAmount;
            this.name = name == null ? "" : name;
            this.lore = lore == null ? new ArrayList<>() : lore;
            this.give = give;
            this.giveAmount = giveAmount;
            this.commands = commands == null ? new ArrayList<>() : commands;
            this.stack = stack;
        }

        /** 是不是「自定义物品」商品。 */
        public boolean custom() {
            return stack != null;
        }

        public boolean givesItem() {
            return stack != null || (give != null && giveAmount > 0);
        }

        public boolean runsCommands() {
            return !commands.isEmpty();
        }

        /** 兑一次实际给几个。 */
        public int amount() {
            if (stack != null) {
                return Math.max(1, stack.getAmount());
            }
            return Math.max(0, giveAmount);
        }

        /** 消息/流水里怎么称呼这件商品：显示名 → 物品自带名 → 材质名。 */
        public String label() {
            if (name != null && !name.isBlank()) {
                return name;
            }
            if (stack != null) {
                ItemMeta meta = stack.getItemMeta();
                if (meta != null && meta.hasDisplayName() && meta.getDisplayName() != null) {
                    return meta.getDisplayName();
                }
                return stack.getType().name();
            }
            return id;
        }

        /** 发货用的物品副本；老式商品按材质现造。 */
        ItemStack reward() {
            if (stack != null) {
                return stack.clone();
            }
            return give == null ? null : new ItemStack(give, Math.max(1, giveAmount));
        }

        /**
         * 换成另一件物品（界面里「用手里这件替换」）。
         *
         * <p>换成自定义物品后清掉 {@code give}，不然重载时会按材质又发一份。</p>
         */
        public void setStack(ItemStack source) {
            ItemStack copy = source.clone();
            int max = Math.max(1, Math.min(64, copy.getMaxStackSize()));
            copy.setAmount(Math.max(1, Math.min(max, copy.getAmount())));
            this.stack = copy;
            this.give = null;
            this.giveAmount = 0;
            this.icon = copy.getType();
            this.iconAmount = copy.getAmount();
        }

        /** 改发货数量：自定义物品改原件数量，老式商品改 give-amount。 */
        public void setAmount(int n) {
            int want = Math.max(1, Math.min(64, n));
            if (stack != null) {
                want = Math.min(want, Math.max(1, stack.getMaxStackSize()));
                stack.setAmount(want);
            } else {
                giveAmount = want;
            }
            iconAmount = Math.max(1, Math.min(64, want));
        }
    }

    private String title = "&8积分兑换";
    /** 商品区上方那行小字（可以写规则）。 */
    private String footer = "&7积分按机器消费获得，花得越多攒得越快";
    private final List<Item> items = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    public String title() {
        return title;
    }

    public String footer() {
        return footer;
    }

    public List<Item> items() {
        return items;
    }

    public List<String> warnings() {
        return warnings;
    }

    public boolean empty() {
        return items.isEmpty();
    }

    /** 按 id 找商品（命令里补全、测试用）。 */
    public Item byId(String id) {
        for (Item it : items) {
            if (it.id.equalsIgnoreCase(id)) {
                return it;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ 编辑

    /** 上架一件物品，价格先给个默认值，管理员再改。 */
    Item addStack(ItemStack source, long cost) {
        Item it = new Item(newId(source.getType()), Math.max(1, cost), source.getType(),
                Math.max(1, Math.min(64, source.getAmount())), "", new ArrayList<>(),
                null, 0, new ArrayList<>(), null);
        it.setStack(source);
        items.add(it);
        return it;
    }

    /** 商品 id 从材质名来（手改文件时看得懂），重名就加序号。 */
    String newId(Material mat) {
        String base = (mat == null ? "item" : mat.name()).toLowerCase(Locale.ROOT);
        if (base.length() > 28) {
            base = base.substring(0, 28);
        }
        String id = base;
        int n = 2;
        while (byId(id) != null) {
            id = base + "_" + n;
            n++;
        }
        return id;
    }

    void remove(int index) {
        if (index >= 0 && index < items.size()) {
            items.remove(index);
        }
    }

    /** 调整顺序：delta 为 -1 前移、+1 后移。 */
    void move(int index, int delta) {
        int to = index + delta;
        if (index < 0 || index >= items.size() || to < 0 || to >= items.size()) {
            return;
        }
        items.add(to, items.remove(index));
    }

    /**
     * 落盘。
     *
     * <p>先写同目录临时文件再整体替换 —— 服务器中途被关掉也不会留下半截 shop.yml
     * 把整家店读空。</p>
     */
    boolean save(File file) {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("title", title);
        yml.set("footer", footer);
        for (Item it : items) {
            String p = "items." + it.id;
            yml.set(p + ".cost", it.cost);
            if (it.stack != null) {
                yml.set(p + ".item", it.stack.clone());
            } else {
                if (it.give != null) {
                    yml.set(p + ".give", it.give.name());
                    yml.set(p + ".give-amount", it.giveAmount);
                }
                if (it.icon != null) {
                    yml.set(p + ".icon", it.icon.name());
                }
                yml.set(p + ".amount", it.iconAmount);
            }
            if (it.name != null && !it.name.isBlank()) {
                yml.set(p + ".name", it.name);
            }
            if (!it.lore.isEmpty()) {
                yml.set(p + ".lore", it.lore);
            }
            if (!it.commands.isEmpty()) {
                yml.set(p + ".commands", it.commands);
            }
        }
        try {
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                return false;
            }
            Path tmp = new File(file.getPath() + ".tmp").toPath();
            Files.writeString(tmp, HEADER + "\n" + yml.saveToString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** 界面里改完直接存回 plugins/MineKUCasino/shop.yml，不用重载。 */
    boolean save(MineKUCasinoPlugin plugin) {
        if (plugin == null) {
            return false;
        }
        if (!warnings.isEmpty()) {
            // 读的时候有被跳过的条目，整份重写就会把它们抹掉 —— 至少留个记录
            plugin.getLogger().warning("[商店] shop.yml 读取时有 " + warnings.size()
                    + " 条警告，本次保存会按已解析的商品重写文件；被跳过的条目不会保留");
        }
        boolean ok = save(new File(plugin.getDataFolder(), "shop.yml"));
        if (!ok) {
            plugin.getLogger().warning("[商店] 写 shop.yml 失败，本次改动只在内存里（重启会丢）");
        }
        return ok;
    }

    // ------------------------------------------------------------------ 读取

    /** 读 shop.yml。文件不存在就先释放一份默认的。 */
    void load(MineKUCasinoPlugin plugin, Logger log) {
        File file = new File(plugin.getDataFolder(), "shop.yml");
        if (!file.isFile()) {
            try {
                plugin.saveResource("shop.yml", false);
            } catch (RuntimeException e) {
                log.warning("没能释放默认 shop.yml：" + e.getMessage());
            }
        }
        loadFile(file, log);
    }

    /** 单独一个入口，离线单测可以指到任意文件。 */
    void loadFile(File file, Logger log) {
        warnings.clear();
        items.clear();
        if (!file.isFile()) {
            warnings.add("找不到 shop.yml，兑换界面会是空的");
            return;
        }
        FileConfiguration cfg;
        try {
            cfg = YamlConfiguration.loadConfiguration(file);
        } catch (RuntimeException e) {
            warnings.add("shop.yml 读不出来（" + e.getMessage() + "），兑换界面会是空的");
            return;
        }
        title = cfg.getString("title", title);
        footer = cfg.getString("footer", footer);

        ConfigurationSection sec = cfg.getConfigurationSection("items");
        if (sec == null) {
            warnings.add("shop.yml 里没有 items 段，兑换界面会是空的");
            return;
        }
        for (String id : sec.getKeys(false)) {
            ConfigurationSection s = sec.getConfigurationSection(id);
            if (s == null) {
                warnings.add("items." + id + " 不是一段配置，已跳过");
                continue;
            }
            Item item = parse(id, s, warnings);
            if (item != null) {
                items.add(item);
            }
        }
        if (items.size() > MAX_ITEMS) {
            warnings.add("shop.yml 有 " + items.size() + " 个商品，界面只摆得下 " + MAX_ITEMS
                    + " 个（多出来的不会显示）");
        }
    }

    /** 解析一个商品（static 便于离线单测：这段写错不会报错，只会让界面空掉）。 */
    static Item parse(String id, ConfigurationSection s, List<String> warnings) {
        long cost = s.getLong("cost", 0L);
        if (cost <= 0 || cost > MAX_COST) {
            warnings.add("items." + id + " 的 cost 要在 1.." + MAX_COST + " 之间，已跳过");
            return null;
        }

        ItemStack stack = null;
        if (s.get("item") != null) {
            try {
                stack = s.getItemStack("item");
            } catch (RuntimeException e) {
                warnings.add("items." + id + ".item 读不出来（" + e.getMessage() + "），已跳过");
                return null;
            }
            if (stack == null) {
                warnings.add("items." + id + ".item 是空的，已跳过");
                return null;
            }
            if (stack.getAmount() <= 0) {
                stack.setAmount(1);
            }
        }

        Material give = stack == null
                ? material(s.getString("give"), null, "items." + id + ".give", warnings)
                : null;
        int giveAmount = stack != null ? 0 : Math.max(0, s.getInt("give-amount", s.getInt("amount", 1)));

        Material icon;
        int iconAmount;
        if (stack != null) {
            // 自定义物品直接用物品本身当图标，材质只是兜底（老界面代码/审计脚本会读它）
            icon = stack.getType();
            iconAmount = Math.max(1, Math.min(64, s.getInt("amount", stack.getAmount())));
        } else {
            String iconName = s.getString("icon");
            icon = iconName == null || iconName.isBlank()
                    ? give
                    : material(iconName, give, "items." + id + ".icon", warnings);
            if (!usable(icon)) {
                warnings.add("items." + id + " 没有可用的图标（icon/give 都没写对），已跳过");
                return null;
            }
            iconAmount = Math.max(1, Math.min(64, s.getInt("amount", Math.max(1, giveAmount))));
        }

        List<String> commands = new ArrayList<>();
        for (String c : s.getStringList("commands")) {
            if (c != null && !c.isBlank()) {
                commands.add(c.trim());
            }
        }
        if (stack == null && give == null && commands.isEmpty()) {
            warnings.add("items." + id + " 既没写 item/give 也没写 commands，兑换了什么也拿不到，已跳过");
            return null;
        }

        String name = s.getString("name", stack != null ? "" : id);
        List<String> lore = new ArrayList<>(s.getStringList("lore"));
        return new Item(id, cost, icon, iconAmount, name, lore, give, giveAmount, commands, stack);
    }

    /**
     * 能不能当界面图标用。
     *
     * <p>{@code isItem()} 要查服务端注册表，离线单测的 JVM 里没有那套东西会直接抛错；
     * 那种情况下只判 null —— 服务端运行时照样走严格校验。</p>
     */
    static boolean usable(Material m) {
        if (m == null) {
            return false;
        }
        try {
            return m.isItem();
        } catch (RuntimeException | LinkageError offline) {
            return true;
        }
    }

    static Material material(String name, Material fallback, String path, List<String> warnings) {
        if (name == null || name.isBlank()) {
            return fallback;
        }
        Material m = Material.matchMaterial(name.trim().toUpperCase(Locale.ROOT));
        if (m == null) {
            warnings.add(path + "=" + name + " 不是有效的材质名");
            return fallback;
        }
        return m;
    }

    // ------------------------------------------------------------------ 展示

    /**
     * 在物品原样基础上补说明。
     *
     * <p>自定义物品的名字、Lore、贴图都来自它自己的数据，这里只加不改 —— 除了管理员
     * 明确填了显示名。追加时先把原 Lore 留着，玩家才看得到属性。</p>
     */
    static ItemStack view(ItemStack base, String name, List<String> extra) {
        if (base == null) {
            return new ItemStack(Material.PAPER);
        }
        ItemStack s = base.clone();
        ItemMeta meta = s.getItemMeta();
        if (meta != null) {
            if (name != null && !name.isBlank()) {
                meta.setDisplayName(Msg.c(name));
            }
            if (extra != null && !extra.isEmpty()) {
                List<String> lore = meta.hasLore() && meta.getLore() != null
                        ? new ArrayList<>(meta.getLore())
                        : new ArrayList<>();
                if (!lore.isEmpty()) {
                    lore.add("");
                }
                for (String line : extra) {
                    lore.add(Msg.c(line));
                }
                meta.setLore(lore);
            }
            s.setItemMeta(meta);
        }
        return s;
    }

    /** 商品在界面上的样子：自定义物品走原件，老式商品走材质。 */
    static ItemStack icon(Item it, List<String> extra) {
        if (it == null) {
            return new ItemStack(Material.PAPER);
        }
        if (it.stack != null) {
            return view(it.stack, it.name, extra);
        }
        return WheelGui.item(it.icon, it.name, extra == null ? List.of() : extra, it.iconAmount);
    }

    /**
     * 自检：造一个物品存进 YAML 再读回来。
     *
     * <p>自定义物品全靠这条序列化链路，它要是不通（不同服务端版本、被别的插件改过
     * 序列化），上架时看起来成功、重载后商品就没了。启动时打一行结论，
     * 省得等到玩家兑换才发现。</p>
     */
    static boolean selfTest() {
        try {
            ItemStack probe = new ItemStack(Material.PAPER, 3);
            ItemMeta meta = probe.getItemMeta();
            if (meta != null) {
                meta.setDisplayName("§e自检");
                probe.setItemMeta(meta);
            }
            YamlConfiguration yml = new YamlConfiguration();
            yml.set("probe", probe);
            ItemStack back = yml.getItemStack("probe");
            return back != null && back.getType() == Material.PAPER && back.getAmount() == 3;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 给格式化用的 id 列表（测试/日志）。 */
    List<String> ids() {
        List<String> out = new ArrayList<>(items.size());
        for (Item it : items) {
            out.add(it.id);
        }
        return out;
    }
}
