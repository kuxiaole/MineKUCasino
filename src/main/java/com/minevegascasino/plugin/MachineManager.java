package com.minevegascasino.plugin;

import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 摇奖机注册表：落盘 + 展示实体（机身 / 三根转轴 / 悬浮标题 / 点击判定框）的生命周期。
 *
 * <p>展示实体一律 {@code setPersistent(false)} 且带 {@code mvcasino:<机器名>} 计分板标签：
 * 不写进世界存档，重启/重载时先按标签清一遍旧实体再重建，避免叠出一堆幽灵机器。</p>
 */
public final class MachineManager {

    public static final String TAG_PREFIX = "mvcasino:";

    private final MineKUCasinoPlugin plugin;
    /** 名字 -> 机器。Folia 下各区域线程会并发查，必须用并发容器。 */
    private final Map<String, Machine> machines = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Machine> byEntity = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 累计建了几次实体 / 拆了几次、以及「整台补齐」发生了几回。
     *
     * <p>用来把「越玩越卡」拆成两种完全不同的病因：<b>累计建数一直涨但拆数跟不上</b>
     * 就是实体在叠；<b>建数和拆数一起涨、都远超机器数</b> 则是机器在被反复重建
     * （典型是区块反复加载卸载）。两种情况修法完全不同，光看实体总数分不出来。</p>
     */
    private final java.util.concurrent.atomic.AtomicLong spawnedTotal = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong despawnedTotal = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong rebuildTotal = new java.util.concurrent.atomic.AtomicLong();

    public long spawnedTotal() {
        return spawnedTotal.get();
    }

    public long despawnedTotal() {
        return despawnedTotal.get();
    }

    public long rebuildTotal() {
        return rebuildTotal.get();
    }
    private final File file;

    public MachineManager(MineKUCasinoPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "machines.yml");
    }

    // ------------------------------------------------------------------ 持久化

    public void load() {
        machines.clear();
        if (!file.isFile()) {
            plugin.getLogger().info("没有 machines.yml，从零开始（用 /slot admin create <名称> 建第一台）");
            return;
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection sec = yml.getConfigurationSection("machines");
        if (sec == null) {
            return;
        }
        for (String name : sec.getKeys(false)) {
            ConfigurationSection s = sec.getConfigurationSection(name);
            if (s == null) {
                continue;
            }
            String world = s.getString("world");
            if (world == null || world.isBlank()) {
                plugin.getLogger().warning("机器 " + name + " 缺少 world 字段，已跳过");
                continue;
            }
            Machine m = new Machine(Machine.Kind.of(s.getString("kind", "slot")), name, world,
                    s.getInt("x"), s.getInt("y"), s.getInt("z"),
                    (float) s.getDouble("yaw", 0.0));
            m.spins = s.getLong("spins", 0L);
            m.moneyIn = s.getDouble("money-in", 0.0);
            m.moneyOut = s.getDouble("money-out", 0.0);
            m.wheelStop = s.getInt("wheel-stop", 0);
            machines.put(name.toLowerCase(Locale.ROOT), m);
        }
        plugin.getLogger().info("已载入 " + machines.size() + " 台游艺中心机器");
    }

    public void save() {
        YamlConfiguration yml = new YamlConfiguration();
        for (Machine m : machines.values()) {
            String base = "machines." + m.name + ".";
            yml.set(base + "kind", m.kind.key());
            yml.set(base + "world", m.worldName);
            yml.set(base + "x", m.bx);
            yml.set(base + "y", m.by);
            yml.set(base + "z", m.bz);
            yml.set(base + "yaw", m.yaw);
            yml.set(base + "wheel-stop", m.wheelStop);
            yml.set(base + "spins", m.spins);
            yml.set(base + "money-in", m.moneyIn);
            yml.set(base + "money-out", m.moneyOut);
        }
        try {
            if (!plugin.getDataFolder().isDirectory() && !plugin.getDataFolder().mkdirs()) {
                plugin.getLogger().warning("无法创建数据目录 " + plugin.getDataFolder());
                return;
            }
            yml.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("保存 machines.yml 失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 查询

    public Collection<Machine> all() {
        return machines.values();
    }

    public Machine get(String name) {
        return name == null ? null : machines.get(name.toLowerCase(Locale.ROOT));
    }

    /** 从被点/被攻击的实体反查机器。 */
    public Machine machineOf(Entity entity) {
        return entity == null ? null : byEntity.get(entity.getUniqueId());
    }

    /**
     * 这个实体是不是本插件摆出来的展示实体。
     *
     * <p>这个方法被 {@code EntityDamageEvent} 每个伤害事件调一次 —— 全服打怪、PVP 全都会进来，
     * 一秒几十上百次。所以先按实体类型一刀切：我们只造 Display 和 Interaction，
     * 玩家和怪物直接 {@code false} 返回，绝不去碰记分板标签（MythicMobs 的怪身上标签一挂一大串）。
     * 类型过了再查 UUID 索引，索引没有再兜底看标签（清残留实体时走的就是这条路）。</p>
     */
    public boolean isOurEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        if (!(entity instanceof Display) && !(entity instanceof Interaction)) {
            return false;
        }
        if (byEntity.containsKey(entity.getUniqueId())) {
            return true;
        }
        for (String tag : entity.getScoreboardTags()) {
            if (tag.startsWith(TAG_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 增删

    /**
     * 建机器：位置取玩家面前那一格，朝向取玩家当前朝向。
     *
     * <p>同一格上已经有机器时直接拒绝。以前不查：创建命令若在中途抛异常，玩家会以为
     * 没建成，换个名字原地再按一次 —— 两套模型就叠在同一个坐标上，每试一次多一套。
     * 现在同格挡死，加上 {@link #spawn} 前的清场，叠实体这条路彻底堵上。</p>
     *
     * @return 建好的机器；位置被占或生成失败返回 {@code null}
     */
    public Machine create(Machine.Kind kind, String name, Location loc, float yaw) {
        String key = name.toLowerCase(Locale.ROOT);
        Machine same = at(loc);
        if (same != null) {
            return null;
        }
        Machine m = new Machine(kind, name, loc.getWorld().getName(),
                loc.getBlockX(), loc.getBlockY(), loc.getBlockZ(), yaw);
        if (machines.putIfAbsent(key, m) != null) {
            return null;
        }
        Location machineLocation = m.at();
        if (Sched.folia() && machineLocation != null && !Bukkit.isOwnedByCurrentRegion(machineLocation)) {
            Sched.runAt(plugin, machineLocation, () -> createAtOwner(m, key));
            save();
            return m;
        }
        createAtOwner(m, key);
        return machines.containsKey(key) ? m : null;
    }

    private void createAtOwner(Machine m, String key) {
        World world = Bukkit.getWorld(m.worldName);
        if (world == null || !ownsAllMachineChunks(m, world)) {
            plugin.getLogger().warning("机器 " + m.name + " 跨越 Folia 区域或世界未加载，已取消生成");
            machines.remove(key, m);
            save();
            return;
        }
        try {
            ensure(m);
        } catch (Throwable t) {
            // 半路失败绝不能留半套实体 + 半条记录：清了回滚，让玩家重试
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "创建机器 " + m.name + " 失败，已回滚", t);
            despawn(m);
            machines.remove(key, m);
            save();
            return;
        }
        save();
    }

    /** 这个位置的锚点格上是不是已经有机器了。 */
    public Machine at(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return null;
        }
        for (Machine m : machines.values()) {
            if (m.bx == loc.getBlockX() && m.by == loc.getBlockY() && m.bz == loc.getBlockZ()
                    && m.worldName.equals(loc.getWorld().getName())) {
                return m;
            }
        }
        return null;
    }

    public Machine create(String name, Location loc, float yaw) {
        return create(Machine.Kind.SLOT, name, loc, yaw);
    }

    public boolean remove(String name) {
        Machine m = get(name);
        if (m == null) {
            return false;
        }
        Location location = m.at();
        if (Sched.folia() && location != null && !Bukkit.isOwnedByCurrentRegion(location)) {
            Sched.runAt(plugin, location, () -> removeAtOwner(m));
            return true;
        }
        removeAtOwner(m);
        return true;
    }

    private void removeAtOwner(Machine m) {
        despawn(m);
        // 拆机器顺手把这一片的残留一起收了：UUID 列表已经清空，同标签的都会被认成残留
        World w = Bukkit.getWorld(m.worldName);
        if (w != null && ownsAllMachineChunks(m, w)) {
            purgeStrays(m, w);
        }
        // 机器没了就别再钉着区块了 —— 但只放掉「没有别的机器压着」的那些，
        // 否则拆一台会把旁边那台的区块一起放掉，它下回区块一卸就丢实体
        for (int[] c : occupiedChunks(m)) {
            if (w != null && ownsAllMachineChunks(m, w)
                    && !anyOtherMachineAt(m, w, c[0], c[1])) {
                w.removePluginChunkTicket(c[0], c[1], plugin);
            }
        }
        machines.remove(m.name.toLowerCase(Locale.ROOT));
        plugin.dropLobby(m);
        save();
    }

    // ------------------------------------------------------------------ 实体

    /** 分帧生成的任务句柄（重载时先取消上一轮，避免重复生成实体）。 */
    private Sched.Handle spawnJob;
    /** 重载或停用后，使排队中的旧区域/全局常加载回调失效。 */
    private final java.util.concurrent.atomic.AtomicLong keepLoadedGeneration =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * 生成全部展示实体。
     *
     * <p>几十台机器就是几百个实体，一次性 {@code world.spawn()} 会让启动/重载卡 100~300 毫秒，
     * 严重时 spigot 直接打 "Can't keep up"。这里每 tick 只做 2 台 —— 单帧开销降到几十微秒，
     * 代价是重载后头一两秒右键会提示机器还没准备好。</p>
     */
    public void spawnAll() {
        if (spawnJob != null) {
            Sched.cancel(spawnJob);
            spawnJob = null;
        }
        List<Machine> pending = new ArrayList<>(machines.values());
        if (pending.isEmpty()) {
            return;
        }
        // 先把机器所占的区块全钉住，再摆实体 —— 顺序反了的话第一轮摆完可能撞上
        // 区块刚加载、实体还没 join 世界的瞬间
        restartKeepLoaded();
        if (pending.size() <= 4) {
            for (Machine m : pending) {
                spawnAt(m);
            }
            return;
        }
        final int frames = (pending.size() + 1) / 2;
        plugin.getLogger().info("展示实体分 " + frames + " 帧生成（共 " + pending.size()
                + " 台，每帧 2 台），避免启动瞬间卡顿");
        spawnJob = Sched.timerGlobal(plugin, new Runnable() {
            private int next;

            @Override
            public void run() {
                int made = 0;
                while (next < pending.size() && made < 2) {
                    spawnAt(pending.get(next++));
                    made++;
                }
                if (next >= pending.size()) {
                    plugin.getLogger().info("展示实体生成完毕：" + pending.size() + " 台 / "
                            + entityCount() + " 个实体");
                    Sched.cancel(spawnJob);
                    spawnJob = null;
                }
            }
        }, 1L, 1L);
    }

    /**
     * 把「摆一台机器」挪到它所在的那条区域线程上。
     *
     * <p>普通核心上就是主线程顺手跑；Folia 上摆实体（world.spawn）只能在坐标所属区域做，
     * 全局节拍里直接 spawn 会抛异常。</p>
     */
    private void spawnAt(Machine m) {
        if (!Sched.folia()) {
            ensureOrWarn(m);
            return;
        }
        org.bukkit.Location loc = m.at();
        if (loc == null) {
            ensureOrWarn(m);
            return;
        }
        Sched.runAt(plugin, loc, () -> ensureOrWarn(m));
    }

    private void ensureOrWarn(Machine m) {
        World w = Bukkit.getWorld(m.worldName);
        if (w == null) {
            plugin.getLogger().warning("机器 " + m.name + " 所在世界 " + m.worldName + " 未加载，跳过");
            return;
        }
        if (!ownsAllMachineChunks(m, w)) {
            plugin.getLogger().warning("机器 " + m.name + " 跨越 Folia 区域，无法安全生成；请将它移离区域边界后重载");
            return;
        }
        // 摆之前先把区块拉起来：展示实体是非持久的，区块不加载就摆不进去；
        // 而 auto 自愈现在要求「区块全加载」才判定，不主动加载就永远补不上。
        for (int[] c : occupiedChunks(m)) {
            if (!w.isChunkLoaded(c[0], c[1])) {
                w.getChunkAt(c[0], c[1]);
            }
        }
        if (!ensure(m)) {
            plugin.getLogger().warning("机器 " + m.name + " 所在世界 " + m.worldName + " 未加载，跳过");
        }
    }

    /**
     * 当前在册的展示实体数，给启动日志和性能排查用。
     *
     * <p>直接用 {@link #expectedEntities} 求和，不另写一套公式 —— 以前这里是
     * "parts + extras + 3"，把非老虎机机型各多算了 1 个（它们没有杠杆和灯罩那两个槽），
     * 结果启动日志报的数比体检报的数大，两条线互相打架。</p>
     */
    public int entityCount() {
        int n = 0;
        for (Machine m : machines.values()) {
            n += expectedEntities(m);
        }
        return n;
    }

    /**
     * 这台机器占地跨了几个区块（1 = 完整落在一个区块里）。
     *
     * <p>骑在区块边界上的机器有个隐患：它的一部分实体在 A 区块、一部分在 B 区块。
     * A 加载而 B 没加载时，{@code alive} 检查会看到部件缺失，于是整台重建；
     * 而重建又会强制加载 B，服务端随后把 B 卸掉 —— 就变成「加载-卸载-丢实体-再重建」。
     * 只用来提示，不阻断，免得误判让玩家玩不了。</p>
     */
    public static int chunkSpan(Machine m) {
        return occupiedChunks(m).size();
    }

    /**
     * 这台机器实际压在哪几个区块上。
     *
     * <p>锚点在机器的中心格，机体按朝向往四个方向之一铺开（Rig.point 把 px=8 映射到偏移 0），
     * 所以四个朝向展开的格子矩形完全不同 —— 以前只按「cols 见方」粗算，
     * 竖向摆放的机器会被误判成不跨块。</p>
     */
    public static List<int[]> occupiedChunks(Machine m) {
        int cols = m.kind.columns();
        int rows = m.kind.rows();
        int dxMin = 0, dxMax = 0, dzMin = 0, dzMax = 0;
        switch (Rig.turns(m.yaw)) {
            case 0 -> {
                dxMax = cols - 1;
                dzMax = rows - 1;
            }
            case 1 -> {
                dxMin = -(rows - 1);
                dzMax = cols - 1;
            }
            case 2 -> {
                dxMin = -(cols - 1);
                dzMin = -(rows - 1);
            }
            default -> {
                dxMax = rows - 1;
                dzMin = -(cols - 1);
            }
        }
        // >> 4 对负数是向下取整，跟区块坐标的定义一致
        int cx0 = (m.bx + dxMin) >> 4;
        int cx1 = (m.bx + dxMax) >> 4;
        int cz0 = (m.bz + dzMin) >> 4;
        int cz1 = (m.bz + dzMax) >> 4;
        List<int[]> out = new ArrayList<>(4);
        for (int cx = cx0; cx <= cx1; cx++) {
            for (int cz = cz0; cz <= cz1; cz++) {
                out.add(new int[]{cx, cz});
            }
        }
        return out;
    }

    /** Called on the machine's region; every chunk the model touches must share that owner. */
    private boolean ownsAllMachineChunks(Machine m, World world) {
        if (!Sched.folia()) {
            return true;
        }
        for (int[] c : occupiedChunks(m)) {
            if (!Bukkit.isOwnedByCurrentRegion(world, c[0], c[1])) {
                return false;
            }
        }
        return true;
    }

    /**
     * 机器占的区块常驻内存。
     *
     * <p>这是「待得越久越卡」的正解：展示实体是非持久的，区块一卸载就被丢掉；
     * 玩家进出赌场会让这几个区块反复装卸，每装一次自愈就判定「部件全没了」→ 整台重建。
     * 重建时旧的 UUID 已经被新一套覆盖，{@link #despawn} 按 UUID 再也找不到它们，
     * 只能留在原地 —— 于是每装卸一轮就多一套模型。</p>
     *
     * <p>反过来，只要区块不卸载，实体就不会丢，自愈永远不会触发，叠加就无从发生。
     * 代价是这几个区块常驻（14 台机器只占 2x2 个区块，显示实体本身不跑 AI、
     * 不参与碰撞和物理，常驻开销基本只有区块本身的方块数据）。</p>
     */
    public void keepLoaded(Machine m, boolean on) {
        if (!plugin.cfg().renderKeepLoaded) {
            return;
        }
        World w = Bukkit.getWorld(m.worldName);
        if (w == null) {
            return;
        }
        if (!ownsAllMachineChunks(m, w)) {
            plugin.getLogger().warning("机器 " + m.name + " 跨越 Folia 区域，跳过区块票据操作");
            return;
        }
        for (int[] c : occupiedChunks(m)) {
            if (on) {
                w.addPluginChunkTicket(c[0], c[1], plugin);
            } else {
                w.removePluginChunkTicket(c[0], c[1], plugin);
            }
        }
    }

    /** 还有没有别的机器压在这个区块上（解钉前要问一句，别把共享区块放掉）。 */
    private boolean anyOtherMachineAt(Machine except, World world, int cx, int cz) {
        for (Machine other : machines.values()) {
            if (other == except || !world.getName().equals(other.worldName)) {
                continue;
            }
            for (int[] c : occupiedChunks(other)) {
                if (c[0] == cx && c[1] == cz) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 全部机器按当前配置重新钉一遍区块（配置改了之后调用）。 */
    public void restartKeepLoaded() {
        long generation = keepLoadedGeneration.incrementAndGet();
        boolean keepLoaded = plugin.cfg().renderKeepLoaded;
        for (Machine m : machines.values()) {
            Location location = m.at();
            if (location == null) {
                continue;
            }
            Runnable job = () -> restartKeepLoadedAt(m, generation, keepLoaded);
            if (Sched.folia()) {
                Sched.runAt(plugin, location, job);
            } else {
                job.run();
            }
        }
    }

    private boolean isCurrentKeepLoaded(Machine m, long generation) {
        return plugin.isEnabled()
                && keepLoadedGeneration.get() == generation
                && get(m.name) == m;
    }

    private void restartKeepLoadedAt(Machine m, long generation, boolean keepLoaded) {
        if (!isCurrentKeepLoaded(m, generation)) {
            return;
        }
        World world = Bukkit.getWorld(m.worldName);
        if (world == null || !ownsAllMachineChunks(m, world)) {
            if (world != null) {
                plugin.getLogger().warning("机器 " + m.name + " 跨越 Folia 区域，跳过区块票据操作");
            }
            return;
        }
        // Plugin tickets belong to the region. Establish retention before scheduling legacy cleanup.
        for (int[] c : occupiedChunks(m)) {
            if (keepLoaded) {
                world.addPluginChunkTicket(c[0], c[1], plugin);
            } else {
                world.removePluginChunkTicket(c[0], c[1], plugin);
            }
        }
        Runnable cleanup = () -> clearLegacyForceLoads(m, generation);
        if (Sched.folia()) {
            Sched.run(plugin, cleanup);
        } else {
            cleanup.run();
        }
    }

    /** Persistent force-load flags are global state on Folia, unlike plugin chunk tickets. */
    private void clearLegacyForceLoads(Machine m, long generation) {
        if (!isCurrentKeepLoaded(m, generation)) {
            return;
        }
        World world = Bukkit.getWorld(m.worldName);
        if (world == null) {
            return;
        }
        for (int[] c : occupiedChunks(m)) {
            if (world.isChunkForceLoaded(c[0], c[1])) {
                world.setChunkForceLoaded(c[0], c[1], false);
                plugin.getLogger().info("清掉区块 " + c[0] + "," + c[1]
                        + " 的持久强制加载标记（旧版本留下的，改用插件级票据）");
            }
        }
    }

    // ------------------------------------------------------------------ 实体体检

    /**
     * 这台机器理论上应该有几个展示实体。
     *
     * <p>实际数量比这个多，就说明世界上还站着「没在册的同一台机器」——
     * 异常中断、旧实例没卸干净、手工改档都会留下这种幽灵实体。它们照样要吃
     * 客户端的渲染预算，叠几套就是几倍掉帧。</p>
     */
    public static int expectedEntities(Machine m) {
        int n = m.kind.partCount() + 2;                  // 机身 + 悬浮标题 + 判定框
        n += switch (m.kind) {
            case SLOT -> 5;                              // 3 根转轴 + 拉杆 + 灯罩
            case WHEEL -> 3;                             // 盘面 + 三角旗 + 灯珠
            case PLINKO -> 2;                            // 弹珠 + 口袋高亮框
            case ROULETTE -> 2;                          // 转子 + 小球
            case DERBY -> 9;                             // 4 只鸭 + 4 道闸门 + 招牌
            case BLACKJACK -> BJ_CARDS;                  // 16 个牌位
            case POKER -> PK_CARDS;                      // 13 个牌位
        };
        return n;
    }

    /** 这台机器自己认领的全部实体 UUID。 */
    private List<UUID> registeredIds(Machine m) {
        List<UUID> ids = new ArrayList<>(32);
        ids.add(m.labelId);
        ids.add(m.hitId);
        ids.add(m.leverId);
        ids.add(m.lightsId);
        ids.addAll(m.parts);
        ids.addAll(m.extras);
        for (UUID id : m.reelIds) {
            ids.add(id);
        }
        return ids;
    }

    /**
     * 机器附近带着本机器标签的全部展示实体。
     *
     * <p>走 {@code getNearbyEntities} 的服务端实体索引，只扫机器周围十几格，
     * 不会像全量遍历那样替全世界几万个实体白跑循环。区域按最大机型放宽到 2 格余量，
     * 再用计分板标签精确匹配 —— 隔壁机器的实体标签不同，不会被误伤。</p>
     */
    private List<Entity> nearbyTagged(Machine m, World world) {
        double r = Math.max(m.kind.columns(), m.kind.rows()) / 2.0 + 2.0;
        Location c = new Location(world, m.bx + 0.5, m.by + 2.0, m.bz + 0.5);
        List<Entity> out = new ArrayList<>(8);
        for (Entity e : world.getNearbyEntities(c, r, 4.5, r)) {
            if (!(e instanceof Display) && !(e instanceof Interaction)) {
                continue;
            }
            if (!e.getScoreboardTags().contains(m.tag())) {
                continue;
            }
            out.add(e);
        }
        return out;
    }

    /**
     * 清掉这台机器「不在册」的同标签实体，返回删了几个。
     *
     * <p><b>这里不能用「机器周围几格」的盒子来查</b>——盒子会漏掉飞出范围的实体
     * （长条机器、朝向斜着放的、跨区块的），漏掉一次就永久留着，下次重建再叠一套。
     * 线上实测就是靠盒子清，实体从 208 涨到了 4311。改成扫全世界、按标签精确匹配：
     * 标签带机器名，不会误伤隔壁机器，代价是一次实体列表遍历（几千个，毫秒级）。</p>
     */
    public int purgeStrays(Machine m, World world) {
        java.util.Set<UUID> mine = new java.util.HashSet<>(registeredIds(m));
        String tag = m.tag();
        if (Sched.folia()) {
            // Folia 不允许「一次调用遍历全世界实体」（别的区域不归这条线程管，直接拦），
            // 改成只清机器周围这一圈：叠出来的实体都定点在同一坐标附近，这一圈足够兜住。
            return purgeNearbyStrays(m, world, mine, tag);
        }
        int removed = 0;
        for (Display d : world.getEntitiesByClass(Display.class)) {
            if (!mine.contains(d.getUniqueId()) && d.getScoreboardTags().contains(tag)) {
                byEntity.remove(d.getUniqueId());
                d.remove();
                removed++;
            }
        }
        for (Interaction i : world.getEntitiesByClass(Interaction.class)) {
            if (!mine.contains(i.getUniqueId()) && i.getScoreboardTags().contains(tag)) {
                byEntity.remove(i.getUniqueId());
                i.remove();
                removed++;
            }
        }
        return removed;
    }

    /**
     * Folia 版清场：只扫机器周围几格（必须在机器所在的区域线程上调用）。
     *
     * <p>读不到（区域正在合并、坐标跨区）就安静跳过 —— 少清一次只会多留几个实体，
     * 从全局线程硬扫却会把整条日志刷满异常。</p>
     */
    private int purgeNearbyStrays(Machine m, World world, java.util.Set<UUID> mine, String tag) {
        double r = Math.max(m.kind.columns(), m.kind.rows()) / 2.0 + 2.0;
        Location c = new Location(world, m.bx + 0.5, m.by + 2.0, m.bz + 0.5);
        int removed = 0;
        try {
            for (Entity e : world.getNearbyEntities(c, r, 4.5, r)) {
                if (!(e instanceof Display) && !(e instanceof Interaction)) {
                    continue;
                }
                if (mine.contains(e.getUniqueId()) || !e.getScoreboardTags().contains(tag)) {
                    continue;
                }
                byEntity.remove(e.getUniqueId());
                e.remove();
                removed++;
            }
        } catch (RuntimeException e) {
            plugin.getLogger().fine("Folia 清场跳过 " + m.name + "：" + e);
        }
        return removed;
    }

    /**
     * 逐台清一遍账外实体，回调里给一共删了几个。
     *
     * <p>这是 Folia 下唯一能跑的清场方式：每台机器排到它自己的区域线程上，只清周围那一圈。
     * 普通核心上直接逐台扫（行为跟以前一样）。</p>
     */
    public void purgeEach(java.util.function.Consumer<Integer> done) {
        List<Machine> all = new ArrayList<>(machines.values());
        if (!Sched.folia()) {
            int removed = 0;
            for (Machine m : all) {
                World w = Bukkit.getWorld(m.worldName);
                if (w != null) {
                    removed += purgeStrays(m, w);
                }
            }
            done.accept(removed);
            return;
        }
        if (all.isEmpty()) {
            done.accept(0);
            return;
        }
        final java.util.concurrent.atomic.AtomicInteger removed =
                new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger left =
                new java.util.concurrent.atomic.AtomicInteger(all.size());
        final java.util.concurrent.atomic.AtomicBoolean sent =
                new java.util.concurrent.atomic.AtomicBoolean();
        Runnable flush = () -> {
            if (sent.compareAndSet(false, true)) {
                done.accept(removed.get());
            }
        };
        for (Machine m : all) {
            Runnable job = () -> {
                try {
                    World w = Bukkit.getWorld(m.worldName);
                    if (w != null) {
                        removed.addAndGet(purgeStrays(m, w));
                    }
                } catch (Throwable ignored) {
                    // 世界在卸 / 区域读不到：这一台这轮跳过
                } finally {
                    if (left.decrementAndGet() == 0) {
                        flush.run();
                    }
                }
            };
            Location loc = m.at();
            if (loc == null) {
                job.run();
            } else {
                Sched.runAt(plugin, loc, job);
            }
        }
        Sched.later(plugin, flush, 100L);
    }

    /** 一台机器的体检结果：应有 / 实际 / 多余（实际 = -1 表示世界没加载）。 */
    public record Health(String name, int expected, int actual) {
        public int extra() {
            return actual < 0 ? 0 : Math.max(0, actual - expected);
        }
    }

    /**
     * 逐台体检，只读不改。
     *
     * <p><b>实体列表只能在「管着这块区域」的线程上读。</b>Folia 下从全局节拍里直接
     * {@code getNearbyEntities} 会被 moonrise 拦下来，日志刷一堆
     * {@code Cannot getEntities asynchronously}，数字还全是 -1。所以这里按机器坐标
     * 逐台排到各自区域线程上算，全部跑完再一次性回调（回调所在的线程不保证）。</p>
     */
    public void audit(java.util.function.Consumer<List<Health>> done) {
        List<Machine> all = new ArrayList<>(machines.values());
        if (!Sched.folia()) {
            List<Health> out = new ArrayList<>(all.size());
            for (Machine m : all) {
                out.add(probe(m));
            }
            done.accept(out);
            return;
        }
        if (all.isEmpty()) {
            done.accept(new ArrayList<>());
            return;
        }
        final Health[] rows = new Health[all.size()];
        final java.util.concurrent.atomic.AtomicInteger left =
                new java.util.concurrent.atomic.AtomicInteger(all.size());
        final java.util.concurrent.atomic.AtomicBoolean sent =
                new java.util.concurrent.atomic.AtomicBoolean();
        Runnable flush = () -> {
            if (!sent.compareAndSet(false, true)) {
                return;
            }
            List<Health> out = new ArrayList<>(all.size());
            for (int i = 0; i < rows.length; i++) {
                Machine m = all.get(i);
                // 没算出来的（世界在卸 / 区域迟迟没跑）报 -1：未知，不当作 0
                out.add(rows[i] != null ? rows[i] : new Health(m.name, expectedEntities(m), -1));
            }
            done.accept(out);
        };
        for (int i = 0; i < all.size(); i++) {
            final int idx = i;
            final Machine m = all.get(i);
            Runnable job = () -> {
                try {
                    rows[idx] = probe(m);
                } catch (Throwable ignored) {
                    rows[idx] = null;
                } finally {
                    if (left.decrementAndGet() == 0) {
                        flush.run();
                    }
                }
            };
            Location loc = m.at();
            if (loc == null) {
                job.run();
            } else {
                Sched.runAt(plugin, loc, job);
            }
        }
        // 兜底：某一台机器的区域一直没排上（世界正在卸载、坐标被并区），2 秒后先交已有结果
        Sched.later(plugin, flush, 40L);
    }

    /**
     * 单台机器的体检，必须在它所在的区域线程上调用。
     *
     * <p>区块没全加载时报 {@code -1}（这时候查不到实体，不代表没摆）—— 机器常常骑在
     * 区块边界上，只查锚点那一块会把「邻块还没装」误算成缺件。</p>
     */
    private Health probe(Machine m) {
        World w = Bukkit.getWorld(m.worldName);
        int actual = -1;
        if (w != null && chunksLoaded(m, w)) {
            try {
                actual = nearbyTagged(m, w).size();
            } catch (RuntimeException e) {
                // 极端情况（区域正在合并/拆分）读不到就当未知
                actual = -1;
            }
        }
        return new Health(m.name, expectedEntities(m), actual);
    }

    /** 这台机器压着的区块是不是全在内存里（缺一个都数不准）。 */
    private boolean chunksLoaded(Machine m, World w) {
        for (int[] c : occupiedChunks(m)) {
            if (!w.isChunkLoaded(c[0], c[1])) {
                return false;
            }
        }
        return true;
    }

    /**
     * 全部机器走一遍自愈，回调里给这一轮真正重建了几台。
     *
     * <p>自愈要读 UUID、必要时还得 spawn/despawn 实体，同样只能在机器所在区域线程上做，
     * 所以 Folia 下逐台排期、全部完成再回调。</p>
     */
    public void ensureAll(java.util.function.Consumer<Integer> done) {
        final long before = rebuildTotal.get();
        List<Machine> all = new ArrayList<>(machines.values());
        if (!Sched.folia()) {
            for (Machine m : all) {
                try {
                    ensure(m);
                } catch (Throwable t) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING,
                            "自愈机器 " + m.name + " 失败", t);
                }
            }
            done.accept((int) (rebuildTotal.get() - before));
            return;
        }
        if (all.isEmpty()) {
            done.accept(0);
            return;
        }
        final java.util.concurrent.atomic.AtomicInteger left =
                new java.util.concurrent.atomic.AtomicInteger(all.size());
        final java.util.concurrent.atomic.AtomicBoolean sent =
                new java.util.concurrent.atomic.AtomicBoolean();
        Runnable flush = () -> {
            if (sent.compareAndSet(false, true)) {
                done.accept((int) (rebuildTotal.get() - before));
            }
        };
        for (Machine m : all) {
            Runnable job = () -> {
                try {
                    ensureOrWarn(m);
                } catch (Throwable t) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING,
                            "自愈机器 " + m.name + " 失败", t);
                } finally {
                    if (left.decrementAndGet() == 0) {
                        flush.run();
                    }
                }
            };
            Location loc = m.at();
            if (loc == null) {
                job.run();
            } else {
                Sched.runAt(plugin, loc, job);
            }
        }
        Sched.later(plugin, flush, 100L);
    }

    /** 全部机器清一遍多余实体，返回删了几个。 */
    public int purgeAll() {
        int removed = 0;
        for (Machine m : machines.values()) {
            World w = Bukkit.getWorld(m.worldName);
            if (w != null) {
                removed += purgeStrays(m, w);
            }
        }
        return removed;
    }

    /**
     * 一次遍历清掉全世界「带本插件标签、却不在任何机器账上」的实体。
     *
     * <p>这是最后一道兜底：不管孤儿是怎么产生的（半套生成、区块装卸、热重载残留），
     * 只要它不在 {@code registeredIds} 里，这里就能收掉。巡检发现「实际 &gt; 应有」时自动跑。</p>
     */
    public int purgeOrphans() {
        if (Sched.folia()) {
            return 0;
        }
        java.util.Set<UUID> live = new java.util.HashSet<>(1024);
        for (Machine m : machines.values()) {
            for (UUID id : registeredIds(m)) {
                if (id != null) {
                    live.add(id);
                }
            }
        }
        int removed = 0;
        for (World w : Bukkit.getWorlds()) {
            for (Display d : w.getEntitiesByClass(Display.class)) {
                if (!live.contains(d.getUniqueId()) && isOurEntity(d)) {
                    byEntity.remove(d.getUniqueId());
                    d.remove();
                    removed++;
                }
            }
            for (Interaction i : w.getEntitiesByClass(Interaction.class)) {
                if (!live.contains(i.getUniqueId()) && isOurEntity(i)) {
                    byEntity.remove(i.getUniqueId());
                    i.remove();
                    removed++;
                }
            }
        }
        if (removed > 0) {
            despawnedTotal.addAndGet(removed);
        }
        return removed;
    }

    /**
     * 全世界带本插件标签的实体，按机器名分组计数。
     *
     * <p>体检只报「总体多了几个」，但排障要知道<b>是哪台在漏</b>：某台机器的数字远超它的
     * 应有值，就说明它的重建没有把旧实体收干净。</p>
     */
    public Map<String, Integer> tagCounts() {
        Map<String, Integer> out = new java.util.TreeMap<>();
        if (Sched.folia()) {
            // This may be called from any command region. Live counts must go through audit().
            return Map.of();
        }
        for (World w : Bukkit.getWorlds()) {
            for (Display d : w.getEntitiesByClass(Display.class)) {
                count(out, d);
            }
            for (Interaction i : w.getEntitiesByClass(Interaction.class)) {
                count(out, i);
            }
        }
        return out;
    }

    private void count(Map<String, Integer> out, Entity entity) {
        for (String tag : entity.getScoreboardTags()) {
            if (tag.startsWith(TAG_PREFIX)) {
                out.merge(tag.substring(TAG_PREFIX.length()), 1, Integer::sum);
                return;
            }
        }
    }

    /**
     * 重建日志的上次时间戳（每台机器 10 分钟最多一条）。
     *
     * <p>补实体本身是正常的（区块卸载就会丢），但如果一台机器每局都重建，
     * 日志里就会规律地刷出来 —— 那就是「越玩越卡」的直接线索，不用再猜。</p>
     */
    private final Map<String, Long> rebuildLogAt = new java.util.concurrent.ConcurrentHashMap<>();
    /** 上次真正执行重建的时间，用来防抖：区块连装连卸时别反复拆建。 */
    private final Map<String, Long> lastRebuildAt = new java.util.concurrent.ConcurrentHashMap<>();

    private void noteRebuild(Machine m, int missing) {
        long now = System.currentTimeMillis();
        Long last = rebuildLogAt.get(m.name);
        if (last != null && now - last < 600_000L) {
            return;
        }
        rebuildLogAt.put(m.name, now);
        plugin.getLogger().info("[重建] 机器 " + m.name + " 有 " + missing + " 个部件不在了（"
                + missingDetail(m) + "），补回一套");
    }

    /**
     * 缺了哪几个部件（只给重建日志看）。
     *
     * <p>只报「本来有 UUID、现在找不到」的：null 表示这类机器根本没有这个槽
     * （老虎机才有拉杆和灯罩），报出来只会干扰判断。</p>
     */
    private String missingDetail(Machine m) {
        List<String> out = new ArrayList<>(6);
        if (m.hitId != null && !alive(m.hitId)) {
            out.add("判定框");
        }
        if (m.labelId != null && !alive(m.labelId)) {
            out.add("标题");
        }
        if (m.leverId != null && !alive(m.leverId)) {
            out.add("拉杆");
        }
        if (m.lightsId != null && !alive(m.lightsId)) {
            out.add("灯罩");
        }
        for (int i = 0; i < m.reelIds.length; i++) {
            if (m.reelIds[i] != null && !alive(m.reelIds[i])) {
                out.add("转轴" + i);
            }
        }
        int body = 0;
        for (UUID id : m.parts) {
            if (!alive(id)) {
                body++;
            }
        }
        if (body > 0) {
            out.add("机身" + body + "/" + m.parts.size());
        }
        int extra = 0;
        for (UUID id : m.extras) {
            if (!alive(id)) {
                extra++;
            }
        }
        if (extra > 0) {
            out.add("动件" + extra + "/" + m.extras.size());
        }
        return out.isEmpty() ? "全部是空槽" : String.join("、", out);
    }

    private int missingCount(Machine m) {
        int n = 0;
        for (UUID id : registeredIds(m)) {
            if (!alive(id)) {
                n++;
            }
        }
        return n;
    }

    /** 保证这台机器的展示实体都在（区块被卸过 / 实体被杀过都能自愈）。 */
    public boolean ensure(Machine m) {
        World world = Bukkit.getWorld(m.worldName);
        if (world == null) {
            return false;
        }
        // 1) 区块没全部加载时，Bukkit.getEntity 一律返回 null —— 这不是「部件丢了」，
        //    只是实体还没进内存。此刻重建会叠出一整套，等区块装完旧实体也回来了。
        //    宁可这一次不补，也绝不在半加载状态下动手。
        for (int[] c : occupiedChunks(m)) {
            if (!world.isChunkLoaded(c[0], c[1])) {
                return true;
            }
        }
        // 一个部件都没有 = 从没生成过（或列表被清过），直接重建
        if (m.parts.isEmpty()) {
            despawn(m);
            spawn(m, world);
            return true;
        }
        if (allAlive(m.parts) && allAlive(m.extras) && alive(m.labelId) && alive(m.hitId)) {
            if (m.kind != Machine.Kind.SLOT) {
                return true;
            }
            if (alive(m.leverId) && alive(m.lightsId)
                    && alive(m.reelIds[0]) && alive(m.reelIds[1]) && alive(m.reelIds[2])) {
                return true;
            }
        }
        // 2) 同一台机器 5 秒内只重建一次：区块连装连卸时，实体 join 世界有延迟，
        //    连着两帧都查不到并不代表真丢了，抖一下就把唯一的一套拆了重建，越抖越乱。
        long now = System.currentTimeMillis();
        Long last = lastRebuildAt.get(m.name);
        if (last != null && now - last < 5000L) {
            return true;
        }
        lastRebuildAt.put(m.name, now);
        rebuildTotal.incrementAndGet();
        noteRebuild(m, missingCount(m));
        despawn(m);
        spawn(m, world);
        return true;
    }

    /**
     * 区块加载时自愈：展示实体是 non-persistent 的，区块一卸载就被丢掉，
     * 连 Interaction 一起没 —— 玩家回来右键不到任何东西，也就永远触发不了重建。
     * 所以必须在区块加载的那一刻把机器补回来。
     *
     * @return 补了几台
     */
    public int ensureAtChunk(World world, int chunkX, int chunkZ) {
        if (machines.isEmpty()) {
            return 0;
        }
        int fixed = 0;
        for (Machine m : machines.values()) {
            if (!nearChunk(m, world, chunkX, chunkZ)) {
                continue;
            }
            if (ensure(m)) {
                fixed++;
            }
        }
        return fixed;
    }

    /** 这个区块旁边有没有机器（纯坐标比较，不碰实体）—— 用来决定要不要排自愈任务。 */
    public boolean hasMachineAtChunk(World world, int chunkX, int chunkZ) {
        for (Machine m : machines.values()) {
            if (nearChunk(m, world, chunkX, chunkZ)) {
                return true;
            }
        }
        return false;
    }

    /** 机器最多占 4x4 格，放宽一格覆盖骑在区块边界上的情况。 */
    private boolean nearChunk(Machine m, World world, int chunkX, int chunkZ) {
        return world.getName().equals(m.worldName)
                && Math.abs((m.bx >> 4) - chunkX) <= 1
                && Math.abs((m.bz >> 4) - chunkZ) <= 1;
    }

    private boolean allAlive(Collection<UUID> ids) {
        // 空列表 = 这类机器本来就没有额外实体（老虎机的 extras 就是空的），
        // 不能当成「缺实体」，否则每开一局都会把整台机器 despawn + spawn 一遍
        if (ids.isEmpty()) {
            return true;
        }
        for (UUID id : ids) {
            if (!alive(id)) {
                return false;
            }
        }
        return true;
    }

    private boolean alive(UUID id) {
        if (id == null) {
            return false;
        }
        Entity e = Bukkit.getEntity(id);
        return e != null && e.isValid();
    }

    private void spawn(Machine m, World world) {
        // 先清场：这个坐标上可能还站着上次异常中断/旧实例留下的同标签实体。
        // 不清就直接摆新的，两套模型会重叠在同一个位置，玩家看到的「实体一直叠加」就是它。
        int strays = purgeStrays(m, world);
        if (strays > 0) {
            plugin.getLogger().warning("机器 " + m.name + " 旁边清掉 " + strays
                    + " 个残留实体（之前叠出来的，已回收）");
        }
        try {
            switch (m.kind) {
                case WHEEL:
                    spawnWheel(m, world);
                    break;
                case DERBY:
                    spawnDerby(m, world);
                    break;
                case PLINKO:
                    spawnPlinko(m, world);
                    break;
                case ROULETTE:
                    spawnRoulette(m, world);
                    break;
                case BLACKJACK:
                    spawnBlackjack(m, world);
                    break;
                case POKER:
                    spawnPoker(m, world);
                    break;
                default:
                    spawnSlot(m, world);
                    break;
            }
            spawnSign(m, world);
        } catch (Throwable t) {
            // 半套实体比没有更糟：已经摆出来的那些没记进 m.parts，下次重建收不回来，
            // 只能靠 purgeStrays 兜底。所以这里先把半套清干净，再把异常抛给调用方。
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "机器 " + m.name + " 生成实体中途失败，已清掉半套", t);
            despawn(m);
            int left = purgeStrays(m, world);   // parts 刚清空，同标签的全收
            if (left > 0) {
                plugin.getLogger().warning("失败后补清 " + left + " 个半套实体");
            }
            throw t;
        }
        // 钉区块放在 try 外面：这是事后加固，出问题也不该把已经摆好的机器当成失败回滚
        keepLoaded(m, true);
    }
    /**
     * 展示实体的渲染距离（倍率）。
     *
     * <p>{@code 1.0} 就是实体的默认距离（约 64 格，受客户端「实体距离」设置影响），
     * 也是这个参数的设计值。之前这里写的是 2.0 / 1.4 / 1.6 —— 等于让 128 格外的玩家
     * 也要把这 100 多个实体画出来：实体渲染不走区块网格缓存，也没有遮挡剔除，
     * 距离拉一倍，同屏实体数量就翻好几倍，纯粹是白烧帧。</p>
     */
    private float viewRange() {
        float v = plugin.cfg().renderViewRange;
        return v <= 0.0f ? 1.0f : v;
    }

    /** 一个展示实体：模型 + 变换 + 剔除盒 + 计分板标签。 */
    private ItemDisplay item(Machine m, World world, Location base, String model,
                             Transformation t, float width, float height,
                             float viewRange, boolean bright) {
        final String tag = m.tag();
        ItemDisplay d = world.spawn(base, ItemDisplay.class, e -> {
            e.setItemStack(Rig.model(model));
            e.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            e.setBillboard(Display.Billboard.FIXED);
            e.setTransformation(t);
            e.setDisplayWidth(width);
            e.setDisplayHeight(height);
            e.setViewRange(viewRange);
            if (bright) {
                e.setBrightness(new Display.Brightness(15, 15));
            }
            e.setPersistent(false);
            e.setInvulnerable(true);
            e.setGravity(false);
            e.addScoreboardTag(tag);
        });
        byEntity.put(d.getUniqueId(), m);
        spawnedTotal.incrementAndGet();
        return d;
    }

    // ------------------------------------------------------------------ 老虎机

    private void spawnSlot(Machine m, World world) {
        final int turns = Rig.turns(m.yaw);
        final float scale = 1.0f;   // 模型自带真实尺寸，缩放会撕开三层接缝，所以不做可调
        Location base = m.base(world);
        for (int i = 0; i < 3; i++) {
            final int part = i;
            ItemDisplay d = item(m, world, base, Rig.bodyKey(part),
                    Rig.part(turns, Rig.point(8, 8 + 16 * part, 8), new Quaternionf(), scale),
                    2.4f, 3.6f, viewRange(), true);
            m.parts.add(d.getUniqueId());
        }

        for (int i = 0; i < 3; i++) {
            final int reel = i;
            int face = m.reelFace[reel] >= 0 ? m.reelFace[reel] : 0;
            int level = m.reelLevel[reel] >= 0 ? m.reelLevel[reel] : 0;
            ItemDisplay drum = item(m, world, base, Rig.drumKey(reel, level, face),
                    Rig.part(turns, Rig.point(Rig.drumCentreX(reel), Rig.AXIS_Y, Rig.AXIS_Z),
                            new Quaternionf(), 1.0f),
                    0.8f, 0.8f, viewRange(), true);
            m.reelIds[reel] = drum.getUniqueId();
            m.reelFace[reel] = face;
            m.reelLevel[reel] = level;
        }

        ItemDisplay lever = item(m, world, base, Rig.leverKey(),
                Rig.part(turns, Rig.point(Rig.LEVER_PIVOT[0], Rig.LEVER_PIVOT[1], Rig.LEVER_PIVOT[2]),
                        new Quaternionf().rotationX((float) Math.toRadians(Rig.LEVER_REST)), 1.0f),
                0.8f, 0.8f, viewRange(), false);
        m.leverId = lever.getUniqueId();

        final int lampLevel = m.lightsLevel >= 0 ? m.lightsLevel : 0;
        ItemDisplay lights = item(m, world, base, Rig.lightsKey(lampLevel),
                Rig.part(turns, Rig.point(Rig.LIGHTS_PIVOT[0], Rig.LIGHTS_PIVOT[1], Rig.LIGHTS_PIVOT[2])),
                1.6f, 0.6f, viewRange(), true);
        m.lightsId = lights.getUniqueId();
        m.lightsLevel = lampLevel;
    }

    // ------------------------------------------------------------------ 财富轮盘

    private void spawnWheel(Machine m, World world) {
        final int turns = Rig.turns(m.yaw);
        Location base = m.base(world);
        for (int part = 0; part < 9; part++) {
            Vector3f cell = Rig.wheelCell(part);
            ItemDisplay d = item(m, world, base, Rig.wheelBodyKey(part),
                    Rig.part(turns, Rig.point(8 + 16 * cell.x, 8 + 16 * cell.y, 8 + 16 * cell.z),
                            new Quaternionf(), 1.0f),
                    3.8f, 3.8f, viewRange(), true);
            m.parts.add(d.getUniqueId());
        }
        int face = Math.max(0, m.wheelFace);
        double turn = Double.isNaN(m.wheelTurn) ? WheelPlan.restTurn(m.wheelStop) : m.wheelTurn;
        ItemDisplay plate = item(m, world, base, Rig.wheelFaceKey(face),
                plateTransform(turns, turn), 3.6f, 3.6f, viewRange(), true);
        m.extras.add(plate.getUniqueId());
        m.wheelFace = face;
        m.wheelTurn = turn;

        ItemDisplay pennant = item(m, world, base, Rig.wheelPennantKey(),
                pennantTransform(turns, 0), 1.6f, 1.6f, viewRange(), false);
        m.extras.add(pennant.getUniqueId());

        ItemDisplay bulbs = item(m, world, base, Rig.wheelBulbsKey(4),
                Rig.part(turns, Rig.point(8, 8, 8)), 3.6f, 3.6f, viewRange(), true);
        m.extras.add(bulbs.getUniqueId());
    }

    /** 盘面绕轴心 (8,11) 转，{@code turn} 以扇区为单位。 */
    static Transformation plateTransform(int turns, double turn) {
        return Rig.part(turns, Rig.point(Rig.WHEEL_AXLE_X, Rig.WHEEL_AXLE_Y, 8),
                new Quaternionf().rotationZ((float) Math.toRadians(-turn * WheelPlan.DEGREES)), 1.0f);
    }

    /** 顶上的三角旗绕铰链 (8,30) 摆。 */
    static Transformation pennantTransform(int turns, double degrees) {
        return Rig.part(turns, Rig.point(Rig.WHEEL_HINGE_X, Rig.WHEEL_HINGE_Y, 0),
                new Quaternionf().rotationZ((float) Math.toRadians(degrees)), 1.0f);
    }

    // ------------------------------------------------------------------ 轮盘赌桌

    private void spawnRoulette(Machine m, World world) {
        final int turns = Rig.turns(m.yaw);
        Location base = m.base(world);
        for (int part = 0; part < 4; part++) {
            Vector3f cell = Rig.rouletteCell(part);
            ItemDisplay d = item(m, world, base, Rig.rouletteBodyKey(part),
                    Rig.part(turns, Rig.point(8 + 16 * cell.x, 8, 8 + 16 * cell.z),
                            new Quaternionf(), 1.0f),
                    2.4f, 1.8f, viewRange(), true);
            m.parts.add(d.getUniqueId());
        }
        ItemDisplay rotor = item(m, world, base, Rig.rouletteRotorKey(),
                rotorTransform(turns, m.rotorAngle), 2.4f, 2.0f, viewRange(), true);
        m.extras.add(rotor.getUniqueId());

        ItemDisplay ball = item(m, world, base, Rig.rouletteBallKey(),
                rouletteBallTransform(turns, 16.0, 12.85, 16.0,
                        RoulettePlan.STOP_ANGLE), 0.8f, 0.8f, viewRange(), true);
        m.extras.add(ball.getUniqueId());
    }

    // ------------------------------------------------------------------ 21 点桌

    /** 桌上一共 16 个牌位：0..7 玩家、8..15 庄家。 */
    static final int BJ_CARDS = 16;
    static final int BJ_PLAYER = 0;
    static final int BJ_DEALER = 8;
    /** 每个牌位最多用几张牌。 */
    static final int BJ_PER_SIDE = 8;

    private void spawnBlackjack(Machine m, World world) {
        final int turns = Rig.turns(m.yaw);
        Location base = m.base(world);
        for (int part = 0; part < 8; part++) {
            Vector3f cell = Rig.blackjackCell(part);
            ItemDisplay d = item(m, world, base, Rig.blackjackBodyKey(part),
                    Rig.part(turns, Rig.point(8 + 16 * cell.x, 8, 8 + 16 * cell.z),
                            new Quaternionf(), 1.0f),
                    5.0f, 2.2f, viewRange(), true);
            m.parts.add(d.getUniqueId());
        }
        double[] shoe = BlackjackLayout.shoe();
        for (int i = 0; i < BJ_CARDS; i++) {
            ItemDisplay d = item(m, world, base, Rig.blackjackCardKey(-1),
                    Rig.card(turns, Rig.bjPoint(shoe[0], shoe[1], shoe[2]), 1.0e-4f),
                    0.6f, 0.7f, viewRange(), true);
            m.extras.add(d.getUniqueId());
            m.bjCard[i] = -1;
        }
    }

    /** 摆一张牌：{@code card = -1} 牌背；{@code scale} 极小时等于收起。 */
    public void setBlackjackCard(Machine m, int slot, int card, double x, double y, double z, float scale) {
        if (slot < 0 || slot >= m.bjCard.length) {
            return;
        }
        ItemDisplay d = extra(m, slot);
        if (d == null) {
            return;
        }
        int c = card < 0 ? -1 : Math.floorMod(card, BlackjackTable.CARDS);
        if (m.bjCard[slot] != c) {
            d.setItemStack(Rig.model(Rig.blackjackCardKey(c)));
            m.bjCard[slot] = c;
        }
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(1);
        d.setTransformation(Rig.card(Rig.turns(m.yaw), Rig.bjPoint(x, y, z), scale));
    }

    /** 把 16 个牌位全部收起（一局打完清台）。 */
    public void clearBlackjack(Machine m) {
        double[] shoe = BlackjackLayout.shoe();
        for (int i = 0; i < m.bjCard.length; i++) {
            setBlackjackCard(m, i, -1, shoe[0], shoe[1], shoe[2], 1.0e-4f);
        }
    }

    // ------------------------------------------------------------------ 扑克桌

    /** 桌上一共 13 个牌位：0..5 三个座位各两张底牌，6..7 庄家，8..12 公共牌。 */
    static final int PK_CARDS = 13;
    static final int PK_SEAT = 0;
    static final int PK_DEALER = 6;
    static final int PK_BOARD = 8;

    private void spawnPoker(Machine m, World world) {
        final int turns = Rig.turns(m.yaw);
        Location base = m.base(world);
        for (int part = 0; part < 12; part++) {
            Vector3f cell = Rig.pokerCell(part);
            ItemDisplay d = item(m, world, base, Rig.pokerBodyKey(part),
                    Rig.part(turns, Rig.point(8 + 16 * cell.x, 8, 8 + 16 * cell.z),
                            new Quaternionf(), 1.0f),
                    5.0f, 2.2f, viewRange(), true);
            m.parts.add(d.getUniqueId());
        }
        double[] shoe = PokerLayout.shoe();
        for (int i = 0; i < PK_CARDS; i++) {
            ItemDisplay d = item(m, world, base, Rig.blackjackCardKey(-1),
                    Rig.pokerCard(turns, Rig.pokerPoint(shoe[0], shoe[1], shoe[2]), 1.0e-4f),
                    0.6f, 0.7f, viewRange(), true);
            m.extras.add(d.getUniqueId());
            m.pkCard[i] = -1;
        }
    }

    /** 摆一张扑克牌：{@code card = -1} 牌背；{@code scale} 极小时等于收起。 */
    public void setPokerCard(Machine m, int slot, int card, double x, double y, double z, float scale) {
        if (slot < 0 || slot >= m.pkCard.length) {
            return;
        }
        ItemDisplay d = extra(m, slot);
        if (d == null) {
            return;
        }
        int c = card < 0 ? -1 : Math.floorMod(card, BlackjackTable.CARDS);
        if (m.pkCard[slot] != c) {
            d.setItemStack(Rig.model(Rig.blackjackCardKey(c)));
            m.pkCard[slot] = c;
        }
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(1);
        d.setTransformation(Rig.pokerCard(Rig.turns(m.yaw), Rig.pokerPoint(x, y, z), scale));
    }

    /** 把 13 个牌位全部收起（一局打完清台）。 */
    public void clearPoker(Machine m) {
        double[] shoe = PokerLayout.shoe();
        for (int i = 0; i < m.pkCard.length; i++) {
            setPokerCard(m, i, -1, shoe[0], shoe[1], shoe[2], 1.0e-4f);
        }
    }

    /** 转子绕桌子中心竖轴转。 */
    static Transformation rotorTransform(int turns, double angle) {
        return Rig.part(turns, Rig.point(Rig.ROULETTE_CENTRE, 0, Rig.ROULETTE_CENTRE),
                new Quaternionf().rotationY((float) angle), 1.0f);
    }

    /** 小球：位置 (x, y, z) 与自转相位。 */
    static Transformation rouletteBallTransform(int turns, double x, double y, double z, double spin) {
        Quaternionf q = new Quaternionf().rotationXYZ((float) (3.0 * spin), 0.0f, (float) (2.0 * spin));
        return Rig.part(turns, Rig.point(x, y, z), q, 2.0f);
    }

    // ------------------------------------------------------------------ 弹珠机

    private void spawnPlinko(Machine m, World world) {
        final int turns = Rig.turns(m.yaw);
        Location base = m.base(world);
        for (int part = 0; part < 9; part++) {
            Vector3f cell = Rig.plinkoCell(part);
            ItemDisplay d = item(m, world, base, Rig.plinkoBodyKey(part),
                    Rig.part(turns, Rig.point(8 + 16 * cell.x, 8 + 16 * cell.y, 8 + 16 * cell.z),
                            new Quaternionf(), 1.0f),
                    3.4f, 3.4f, viewRange(), true);
            m.parts.add(d.getUniqueId());
        }
        ItemDisplay ball = item(m, world, base, Rig.plinkoBallKey(),
                ballTransform(turns, PlinkoPlan.CENTRE_X, PlinkoPlan.CHUTE_Y, 0.0f),
                0.8f, 0.8f, viewRange(), true);
        m.extras.add(ball.getUniqueId());

        ItemDisplay rim = item(m, world, base, Rig.plinkoRimKey(false),
                rimTransform(turns, 4), 1.2f, 1.2f, viewRange(), true);
        m.extras.add(rim.getUniqueId());
        m.plinkoRim = -1;
    }

    /** 球在板坐标 (x, y) 处的变换；scale 0 = 收起（出球口里不显示）。 */
    static Transformation ballTransform(int turns, double x, double y, float scale) {
        float s = Math.max(0.0f, scale);
        if (s <= 0.0f) {
            // 塞到板后面去，比缩放成 0 更稳（缩放 0 在某些客户端会留下一个点）
            return Rig.part(turns, Rig.plinkoPoint(PlinkoPlan.CENTRE_X, PlinkoPlan.CHUTE_Y, -40.0),
                    new Quaternionf(), 1.0e-4f);
        }
        return Rig.part(turns, Rig.plinkoPoint(x, y, PlinkoPlan.BALL_Z),
                new Quaternionf(), 2.0f * s);
    }

    /** 口袋高亮框：{@code pocket < 0} 时藏到板后。 */
    static Transformation rimTransform(int turns, int pocket) {
        if (pocket < 0) {
            return Rig.part(turns, Rig.plinkoPoint(PlinkoPlan.CENTRE_X, PlinkoPlan.CHUTE_Y, -40.0),
                    new Quaternionf(), 1.0e-4f);
        }
        return Rig.part(turns, Rig.plinkoPoint(PlinkoPlan.pocketX(pocket), 13.0, 13.6),
                new Quaternionf(), 1.4f);
    }

    // ------------------------------------------------------------------ 鸭子赛跑

    private void spawnDerby(Machine m, World world) {
        final int turns = Rig.turns(m.yaw);
        Location base = m.base(world);
        for (int part = 0; part < 12; part++) {
            Vector3f cell = Rig.derbyCell(part);
            ItemDisplay d = item(m, world, base, Rig.derbyBodyKey(part),
                    Rig.part(turns, Rig.point(8 + 16 * cell.x, 8, 8 + 16 * cell.z),
                            new Quaternionf(), 1.0f),
                    4.8f, 3.8f, viewRange(), false);
            m.parts.add(d.getUniqueId());
        }
        for (int lane = 0; lane < 4; lane++) {
            ItemDisplay duck = item(m, world, base, Rig.derbyDuckKey(lane),
                    duckTransform(turns, lane, RacePlan.START_Z, 0, 0), 0.8f, 0.8f, viewRange(), false);
            m.extras.add(duck.getUniqueId());
        }
        for (int lane = 0; lane < 4; lane++) {
            ItemDisplay gate = item(m, world, base, Rig.derbyGateKey(),
                    gateTransform(turns, lane, 1.0), 1.0f, 0.5f, viewRange(), false);
            m.extras.add(gate.getUniqueId());
        }
        ItemDisplay sign = item(m, world, base, Rig.derbySignKey(0),
                // 招牌模型整体往左挪了 16 px（元素坐标必须在 -16..32 内），所以锚点相应右移
                Rig.part(turns, Rig.dpoint(24, 8, 8)), 3.2f, 1.2f, viewRange(), true);
        m.extras.add(sign.getUniqueId());
    }

    /** 一只鸭子的变换：位置 (x, 13+lift, z)，绕自身 X 轴俯仰。 */
    static Transformation duckTransform(int turns, int lane, double z, double pitch, double lift) {
        return Rig.part(turns, Rig.dpoint(RacePlan.LANE_X[lane], RacePlan.DUCK_Y + lift, z),
                new Quaternionf().rotationX((float) pitch), 1.0f);
    }

    /** 闸门：{@code gate} 0 = 挡着，1 = 沉下去。 */
    static Transformation gateTransform(int turns, int lane, double gate) {
        return Rig.part(turns, Rig.dpoint(RacePlan.LANE_X[lane],
                RacePlan.GATE_Y - RacePlan.GATE_SINK * gate, RacePlan.GATE_Z));
    }

    // ------------------------------------------------------------------ 标题与判定框

    /**
     * 判定框中心的世界坐标。
     *
     * <p>生成本体和「站得够不够近」两处必须用同一个点，所以抽成一个方法 ——
     * 两边各算一遍迟早会算歪。</p>
     */
    public Location hitCentre(Machine m) {
        World world = Bukkit.getWorld(m.worldName);
        if (world == null) {
            return null;
        }
        return centreAt(m, world, m.hitOffsetY());
    }

    /**
     * 机器几何中心（世界坐标），{@code dy} 是离锚点底面的高度。
     *
     * <p>判定框和头顶悬浮字共用这一个点：桌子宽/深是偶数格时锚点只压在边格上，
     * 机身中心比锚点格中心偏出半格，两处各算一遍迟早有一边歪。</p>
     */
    private Location centreAt(Machine m, World world, double dy) {
        Vector3f local = Rig.point(8 + 16 * m.hitCentreX(), 0, 8 + 16 * m.hitCentreZ());
        Vector3f c = Rig.facing(Rig.turns(m.yaw)).transform(local, new Vector3f());
        return m.base(world).add(c.x, dy, c.z);
    }

    /**
     * 判定框表面之外还允许隔多远点到（米）。
     *
     * <p>实体交互距离本身就有 3 米（1.20.5 起 {@code entity_interaction_range} 默认 3.0），
     * 光靠判定框收不干净：框哪怕只比模型大 0.3 米，玩家站在四米外照样能点到。
     * 这里再压一道「必须走近」的闸，1.6 米 ≈ 站在机器前面一两格，手够得到的位置。</p>
     */
    static final double REACH_MARGIN = 1.6;

    /** 点到判定框表面的距离（米），站在框里 = 0。纯算术，离线可测。 */
    static double gapToHitbox(double px, double py, double pz,
                              double cx, double cy, double cz,
                              float width, float height) {
        double half = width / 2.0;
        double halfH = height / 2.0;
        double dx = Math.max(0.0, Math.abs(px - cx) - half);
        double dz = Math.max(0.0, Math.abs(pz - cz) - half);
        double dy = Math.max(0.0, Math.abs(py - cy) - halfH);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** 这名玩家离这台机器是不是太远了（远到不该摸到界面）。 */
    public boolean tooFarToUse(Player p, Machine m) {
        Location c = hitCentre(m);
        if (c == null) {
            return false;
        }
        return gapToHitbox(p.getX(), p.getEyeLocation().getY(), p.getZ(),
                c.getX(), c.getY(), c.getZ(), m.hitWidth(), m.hitHeight()) > REACH_MARGIN;
    }

    private void spawnSign(Machine m, World world) {
        final String tag = m.tag();
        double labelY = m.kind == Machine.Kind.SLOT ? 3.35 : (m.kind == Machine.Kind.WHEEL ? 2.9 : 2.3);
        // 对准机身中心而不是锚点格中心：偶数格宽的桌子锚点在边格，用 base()+0.5 会歪半格
        Location labelLoc = centreAt(m, world, labelY);
        TextDisplay label = world.spawn(labelLoc, TextDisplay.class, d -> {
            d.text(LegacyComponentSerializer.legacyAmpersand().deserialize(plugin.cfg().labelFor(m.kind)));
            d.setBillboard(Display.Billboard.CENTER);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setSeeThrough(true);
            d.setShadowed(true);
            d.setPersistent(false);
            d.setInvulnerable(true);
            d.setGravity(false);
            d.setViewRange(viewRange());
            d.addScoreboardTag(tag);
        });
        m.labelId = label.getUniqueId();
        byEntity.put(m.labelId, m);
        spawnedTotal.incrementAndGet();

        // 判定框对准机器几何中心（本地偏移按朝向旋转），否则长条机器的远端一截点不到
        Location hitLoc = hitCentre(m);
        if (hitLoc == null) {
            return;
        }
        Interaction hit = world.spawn(hitLoc, Interaction.class, i -> {
            i.setInteractionWidth(m.hitWidth());
            i.setInteractionHeight(m.hitHeight());
            i.setResponsive(true);
            i.setPersistent(false);
            i.setInvulnerable(true);
            i.setGravity(false);
            i.addScoreboardTag(tag);
        });
        m.hitId = hit.getUniqueId();
        byEntity.put(m.hitId, m);
        spawnedTotal.incrementAndGet();
    }

    /**
     * 千分位；榜上数字动辄五六位，不分组根本读不出量级。
     *
     * <p>手写而不是 {@code String.format("%,d")}：这个函数在每次开界面时被调用几十次
     * （每个格子的价格、每个榜位），{@code String.format} 走 Formatter 解析，单次 1~4 µs，
     * 一屏就要几十微秒；手写版是纯位运算，约 30 ns，还顺手省掉一堆临时对象。
     * 输出与 {@code %,d} 逐字符一致（负数、0、Long.MIN_VALUE 都测过）。</p>
     */
    static String fmt(long v) {
        if (v == Long.MIN_VALUE) {
            return "-9,223,372,036,854,775,808";
        }
        boolean neg = v < 0;
        long abs = neg ? -v : v;
        char[] buf = new char[25];
        int p = buf.length;
        int digits = 0;
        do {
            if (digits > 0 && digits % 3 == 0) {
                buf[--p] = ',';
            }
            buf[--p] = (char) ('0' + (int) (abs % 10));
            abs /= 10;
            digits++;
        } while (abs > 0);
        if (neg) {
            buf[--p] = '-';
        }
        return new String(buf, p, buf.length - p);
    }

    static String kindName(Machine.Kind kind) {
        return switch (kind) {
            case WHEEL -> "幸运转盘";
            case DERBY -> "鸭子赛跑";
            case PLINKO -> "弹珠台";
            case ROULETTE -> "色彩转盘";
            case BLACKJACK -> "二十一点";
            case POKER -> "扑克桌";
            default -> "转轴机";
        };
    }

    public void despawn(Machine m) {
        if (m == null) {
            return;
        }
        if (Sched.folia()) {
            Location location = m.at();
            if (location == null) {
                return; // The world is unavailable; its non-persistent display entities are already gone.
            }
            if (!Bukkit.isOwnedByCurrentRegion(location)) {
                Sched.runAt(plugin, location, () -> despawn(m));
                return;
            }
        }
        List<UUID> ids = new ArrayList<>(24);
        ids.add(m.labelId);
        ids.add(m.hitId);
        ids.add(m.leverId);
        ids.add(m.lightsId);
        ids.addAll(m.parts);
        ids.addAll(m.extras);
        for (UUID id : m.reelIds) {
            ids.add(id);
        }
        for (UUID id : ids) {
            if (id == null) {
                continue;
            }
            byEntity.remove(id);
            Entity e = Bukkit.getEntity(id);
            if (e != null && e.isValid()) {
                e.remove();
                despawnedTotal.incrementAndGet();
            }
        }
        m.labelId = null;
        m.hitId = null;
        m.leverId = null;
        m.lightsId = null;
        m.parts.clear();
        m.extras.clear();
        for (int i = 0; i < 3; i++) {
            m.reelIds[i] = null;
        }
        m.busy = false;
    }

    public void despawnAll() {
        keepLoadedGeneration.incrementAndGet();
        for (Machine m : machines.values()) {
            despawn(m);
        }
    }

    /**
     * 插件卸下时的收尾：先掐掉分帧生成任务，再清实体。
     *
     * <p>顺序不能反 —— 生成任务是每 tick 跑一次的，若先 {@link #despawnAll()} 再停任务，
     * 下一 tick 那半批机器又会被重新摆出来，重载后就在世界里留下一堆点不动的影子实体。</p>
     */
    public void shutdown() {
        if (spawnJob != null) {
            Sched.cancel(spawnJob);
            spawnJob = null;
        }
        try {
            despawnAll();
        } catch (RuntimeException e) {
            // Folia 关服时这里不在区域线程上，实体本来就随世界一起没了，记一行就够
            plugin.getLogger().fine("卸载时清理展示实体失败（Folia 跨线程）：" + e);
        }
        byEntity.clear();
        // despawnAll 已经把账本清空，此刻世界里带本插件标签、却不在任何账上的实体
        // 全是收不回来的残留 —— 趁卸载一并清掉，别留给下次启动的 cleanStale。
        int orphans = 0;
        try {
            orphans = purgeOrphans();
        } catch (RuntimeException ignored) {
            // 同上：Folia 下交给世界卸载
        }
        if (orphans > 0) {
            plugin.getLogger().info("卸载时清掉 " + orphans + " 个账外实体");
        }
    }

    /** 清掉世界存档里残留的本插件实体（上次非正常退出 / 手动 reload 留下的）。 */
    public int cleanStale() {
        // Folia：全世界的实体列表只能在各自区域线程遍历，全局线程上一把扫会直接抛异常。
        // 展示实体本身是 non-persistent 的，正常关服不会有残留，这里跳过不影响正确性。
        if (Sched.folia()) {
            return 0;
        }
        int removed = 0;
        for (World w : Bukkit.getWorlds()) {
            // 只捞我们会造的两类实体：模型/装饰插件可能在世界里摆着成千上万个 Display，
            // 「遍历全部实体再逐个判断」等于替别人的实体白跑一遍循环。
            // 按类型取子集后，循环里只剩我们自己可能认识的对象。
            for (Display d : w.getEntitiesByClass(Display.class)) {
                if (isOurEntity(d)) {
                    d.remove();
                    removed++;
                }
            }
            for (Interaction i : w.getEntitiesByClass(Interaction.class)) {
                if (isOurEntity(i)) {
                    i.remove();
                    removed++;
                }
            }
        }
        byEntity.clear();
        return removed;
    }

    /** 转轴与拉杆归位（重载 / 中断后把机器摆回静止状态）。 */
    public void resetReels(Machine m) {
        for (int i = 0; i < 3; i++) {
            m.reelTurn[i] = 0.0;
            m.reelFace[i] = -1;
            m.reelLevel[i] = -1;
            setDrum(m, i, 0, 0, 0.0, 0);
        }
        setLever(m, Rig.LEVER_REST, 0);
    }

    public ItemDisplay part(Machine m, int index) {
        if (index < 0 || index >= m.parts.size()) {
            return null;
        }
        Entity e = Bukkit.getEntity(m.parts.get(index));
        return e instanceof ItemDisplay d ? d : null;
    }

    /** 会动的第 index 个部件（轮盘：盘面/旗/灯；鸭子：4 鸭 + 4 闸门 + 招牌）。 */
    public ItemDisplay extra(Machine m, int index) {
        if (index < 0 || index >= m.extras.size()) {
            return null;
        }
        Entity e = Bukkit.getEntity(m.extras.get(index));
        return e instanceof ItemDisplay d ? d : null;
    }

    public ItemDisplay drum(Machine m, int index) {
        if (index < 0 || index > 2 || m.reelIds[index] == null) {
            return null;
        }
        Entity e = Bukkit.getEntity(m.reelIds[index]);
        return e instanceof ItemDisplay d ? d : null;
    }

    /**
     * 摆一根转轴：换「停位 × 模糊档」的模型（只在真的变了时才发物品包），再把剩余的小数角补上。
     *
     * @param face  停位 0..7（正前方是哪个符号）
     * @param level 模糊档 0 清晰 / 1 中 / 2 强
     * @param angle 相对停位的角度（-22.5..22.5 之间，超了应该换 face）
     * @param ticks 客户端插值时长；0 = 立即到位（换模型那一帧用）
     */
    public void setDrum(Machine m, int reel, int face, int level, double angle, int ticks) {
        ItemDisplay d = drum(m, reel);
        if (d == null) {
            return;
        }
        int f = Math.floorMod(face, Rig.FACES);
        if (m.reelFace[reel] != f || m.reelLevel[reel] != level) {
            d.setItemStack(Rig.model(Rig.drumKey(reel, level, f)));
            m.reelFace[reel] = f;
            m.reelLevel[reel] = level;
            ticks = 0;
        }
        int turns = Rig.turns(m.yaw);
        Quaternionf local = new Quaternionf().rotationX((float) Math.toRadians(angle));
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(Math.max(0, ticks));
        d.setTransformation(Rig.part(turns,
                Rig.point(Rig.drumCentreX(reel), Rig.AXIS_Y, Rig.AXIS_Z), local, 1.0f));
    }

    /** 拉杆摆动到指定角度（静止 = 0，拉下约 -35°）。 */
    public void setLever(Machine m, double degrees, int ticks) {
        if (m.leverId == null) {
            return;
        }
        Entity e = Bukkit.getEntity(m.leverId);
        if (!(e instanceof ItemDisplay d)) {
            return;
        }
        int turns = Rig.turns(m.yaw);
        Quaternionf local = new Quaternionf().rotationX((float) Math.toRadians(degrees));
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(Math.max(0, ticks));
        d.setTransformation(Rig.part(turns,
                Rig.point(Rig.LEVER_PIVOT[0], Rig.LEVER_PIVOT[1], Rig.LEVER_PIVOT[2]), local, 1.0f));
    }

    /** 灯罩亮度档（0 亮 / 1 中 / 2 暗）：灯珠是自发光面，只能换模型，不能靠实体光照压暗。 */
    public void setLights(Machine m, int level) {
        if (m.lightsId == null) {
            return;
        }
        int l = Math.floorMod(level, 3);
        if (m.lightsLevel == l) {
            return;
        }
        Entity e = Bukkit.getEntity(m.lightsId);
        if (e instanceof ItemDisplay d) {
            d.setItemStack(Rig.model(Rig.lightsKey(l)));
            m.lightsLevel = l;
        }
    }

    /** 改机器头顶的悬浮标题（摇奖中给个「转动中」的反馈）。 */
    public void setLabel(Machine m, String legacyText) {
        final UUID id = m.labelId;
        if (id == null) {
            return;
        }
        if (Sched.folia()) {
            // Folia：改实体必须在它所在的那条区域线程上，排过去（文字晚一 tick，肉眼看不出来）
            Location loc = m.at();
            if (loc != null) {
                Sched.runAt(plugin, loc, () -> writeLabel(id, legacyText));
                return;
            }
        }
        writeLabel(id, legacyText);
    }

    /** 真正把文字写进标题实体（Folia 下必须在机器所在区域线程上调用）。 */
    private void writeLabel(UUID id, String legacyText) {
        Entity e = Bukkit.getEntity(id);
        if (e instanceof TextDisplay td) {
            try {
                td.text(LegacyComponentSerializer.legacyAmpersand().deserialize(legacyText));
            } catch (RuntimeException ignored) {
                // 实体刚好被拆了 / 区域正在合并：标题是装饰，掉了下次会重写
            }
        }
    }

    // ------------------------------------------------------------------ 轮盘 / 鸭子

    /** 轮盘会动的三个部件在 {@code extras} 里的下标。 */
    static final int WHEEL_PLATE = 0;
    static final int WHEEL_PENNANT = 1;
    static final int WHEEL_BULBS = 2;
    /** 弹珠机：1 颗球、1 个口袋框。 */
    static final int PLINKO_BALL = 0;
    static final int PLINKO_RIM = 1;
    /** 轮盘赌桌：1 个转子、1 颗球。 */
    static final int ROULETTE_ROTOR = 0;
    static final int ROULETTE_BALL = 1;
    /** 鸭子：4 只鸭、4 道闸门、1 块招牌。 */
    static final int DERBY_DUCK = 0;
    static final int DERBY_GATE = 4;
    static final int DERBY_SIGN = 8;

    /** 摆盘面：转角 + 清晰度档（只在档位真的变了时才换模型，省带宽）。 */
    public void setWheelPlate(Machine m, double turn, int face, int ticks) {
        ItemDisplay d = extra(m, WHEEL_PLATE);
        if (d == null) {
            return;
        }
        int f = Math.floorMod(face, 3);
        if (m.wheelFace != f) {
            d.setItemStack(Rig.model(Rig.wheelFaceKey(f)));
            m.wheelFace = f;
            ticks = 0;
        }
        if (Anim.moved(turn, m.wheelTurn, 1.0e-4) || ticks == 0) {
            m.wheelTurn = turn;
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(Math.max(0, ticks));
            d.setTransformation(plateTransform(Rig.turns(m.yaw), turn));
        }
    }

    public void setWheelBulbs(Machine m, int level) {
        ItemDisplay d = extra(m, WHEEL_BULBS);
        if (d == null) {
            return;
        }
        d.setItemStack(Rig.model(Rig.wheelBulbsKey(level)));
    }

    public void setPennant(Machine m, double degrees, int ticks) {
        ItemDisplay d = extra(m, WHEEL_PENNANT);
        if (d == null) {
            return;
        }
        double clamped = Math.max(-36.0, Math.min(36.0, degrees));
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(Math.max(0, ticks));
        d.setTransformation(pennantTransform(Rig.turns(m.yaw), clamped));
    }

    /** 摆一只鸭子：赛道进度 z + 俯仰 + 腾空。 */
    public void setDuck(Machine m, int lane, double z, double pitch, double lift, int ticks) {
        ItemDisplay d = extra(m, DERBY_DUCK + lane);
        if (d == null) {
            return;
        }
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(Math.max(0, ticks));
        d.setTransformation(duckTransform(Rig.turns(m.yaw), lane, z, pitch, lift));
    }

    /** 闸门：0 挡着 / 1 沉下去。 */
    public void setGate(Machine m, int lane, double gate, int ticks) {
        ItemDisplay d = extra(m, DERBY_GATE + lane);
        if (d == null) {
            return;
        }
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(Math.max(0, ticks));
        d.setTransformation(gateTransform(Rig.turns(m.yaw), lane, gate));
    }

    /** 摆转子。 */
    public void setRotor(Machine m, double angle) {
        ItemDisplay d = extra(m, ROULETTE_ROTOR);
        if (d == null) {
            return;
        }
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(1);
        d.setTransformation(rotorTransform(Rig.turns(m.yaw), angle));
    }

    /** 摆轮盘小球。 */
    public void setRouletteBall(Machine m, double x, double y, double z, double spin) {
        ItemDisplay d = extra(m, ROULETTE_BALL);
        if (d == null) {
            return;
        }
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(1);
        d.setTransformation(rouletteBallTransform(Rig.turns(m.yaw), x, y, z, spin));
    }

    /** 摆球：板坐标 (x, y)，scale 0 = 收起。 */
    public void setPlinkoBall(Machine m, double x, double y, float scale) {
        ItemDisplay d = extra(m, PLINKO_BALL);
        if (d == null) {
            return;
        }
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(0);
        d.setTransformation(ballTransform(Rig.turns(m.yaw), x, y, scale));
    }

    /** 口袋高亮：{@code pocket < 0} 收起。 */
    public void setPlinkoRim(Machine m, int pocket, boolean lit) {
        ItemDisplay d = extra(m, PLINKO_RIM);
        if (d == null) {
            return;
        }
        int p = pocket < 0 ? -1 : Math.floorMod(pocket, PlinkoTable.POCKETS);
        if (p != m.plinkoRim) {
            d.setItemStack(Rig.model(Rig.plinkoRimKey(lit && p >= 0)));
            m.plinkoRim = p;
        } else if (p >= 0) {
            d.setItemStack(Rig.model(Rig.plinkoRimKey(lit)));
        }
        d.setTransformation(rimTransform(Rig.turns(m.yaw), p));
    }

    /** 招牌 12 颗灯的流水档。 */
    public void setDerbySign(Machine m, int level) {
        ItemDisplay d = extra(m, DERBY_SIGN);
        if (d == null) {
            return;
        }
        d.setItemStack(Rig.model(Rig.derbySignKey(level)));
    }
}
