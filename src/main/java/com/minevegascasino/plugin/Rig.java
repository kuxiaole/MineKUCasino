package com.minevegascasino.plugin;

import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.key.Key;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 展示实体的几何与模型来源。
 *
 * <p>所有坐标常量采用本插件的 {@code SlotMachineRenderGeometry}：
 * 每单位是 1/16 方块，坐标系是「机器本地」（正面朝 +Z，锚点方块底部中心为原点）。</p>
 *
 * <p>ItemDisplay 的模型变换约定（和 Paper 客户端一致）：
 * <pre>world = entity + T + L * R180 * (m/16 - 0.5)</pre>
 * 其中 {@code m} 是模型坐标（0..16），所以模型中心 (8,8,8) 正好落在 {@code entity + T} 上。</p>
 */
final class Rig {

    /** 一层机身一段模型：下半柜 / 上半柜 / 顶棚招牌。 */
    static final String[] BODY = {"lower", "upper", "top"};

    /** 三根转轴的左端 X（轴心 = 左端 + 半宽）。 */
    static final double[] DRUM_X0 = {-0.5, 5.5, 11.5};
    static final double DRUM_WIDTH = 5.0;
    /** 转轴轴心的高度与前后位置（下半柜坐标）。 */
    static final double AXIS_Y = 25.75;
    static final double AXIS_Z = 4.497182503956605;
    /** 拉杆支点。 */
    static final double[] LEVER_PIVOT = {20.6, 9.5, 8.0};
    /** 顶灯中心（在顶层坐标里，即下半柜 +32）。 */
    static final double[] LIGHTS_PIVOT = {8.0, 40.0, 8.0};

    /** 一圈 8 个停位，每个 45°。 */
    static final int FACES = 8;
    static final double DEGREES_PER_FACE = 45.0;
    /** 拉杆静止角度。 */
    static final double LEVER_REST = 0.0;

    static final Quaternionf R180 = new Quaternionf().rotationY((float) Math.PI);

    private Rig() {
    }

    /** 一个只用于展示的物品：纸 + item_model 组件，客户端按资源包里的模型画。 */
    static ItemStack model(String key) {
        ItemStack stack = ItemStack.of(Material.PAPER);
        stack.setData(DataComponentTypes.ITEM_MODEL, Key.key(key));
        return stack;
    }

    static String bodyKey(int part) {
        return "roulettecasino:block/slot_machine_" + BODY[part];
    }

    static String drumKey(int reel, int level, int face) {
        return "minevegascasino:block/drum_" + reel + "_" + level + "_" + face;
    }

    static String leverKey() {
        return "minevegascasino:block/lever";
    }

    /** 灯罩的三档亮度模型：0 亮 / 1 中 / 2 暗（灯珠是自发光，调亮度只能换模型）。 */
    static String lightsKey(int level) {
        return "minevegascasino:block/lights_" + Math.floorMod(level, 3);
    }

    // ------------------------------------------------------------------ 财富轮盘

    /** 9 块外壳（3x3，part 4 是锚点）。 */
    static String wheelBodyKey(int part) {
        return "roulettecasino:block/fortune_wheel_" + part;
    }

    /** 盘面三档清晰度。 */
    static String wheelFaceKey(int level) {
        return "minevegascasino:block/wheel_face_" + Math.floorMod(level, 3);
    }

    /** 16 颗灯珠的八档亮法。 */
    static String wheelBulbsKey(int level) {
        return "minevegascasino:block/wheel_bulbs_" + Math.floorMod(level, 8);
    }

    static String wheelPennantKey() {
        return "minevegascasino:block/wheel_pennant";
    }

    /** 盘面轴心与平面（机器坐标系，单位像素）。 */
    static final double WHEEL_AXLE_X = 8.0;
    static final double WHEEL_AXLE_Y = 11.0;
    static final double WHEEL_PLATE_Z = 11.0;
    /** 三角旗铰链。 */
    static final double WHEEL_HINGE_X = 8.0;
    static final double WHEEL_HINGE_Y = 30.0;

    // ------------------------------------------------------------------ 鸭子赛跑

    /** 12 块外壳（3 列 x 4 行，part 10 是锚点）。 */
    static String derbyBodyKey(int part) {
        return "roulettecasino:block/duck_derby_" + part;
    }

    static String derbyDuckKey(int lane) {
        return "minevegascasino:block/derby_duck_" + Math.floorMod(lane, 4);
    }

    static String derbyGateKey() {
        return "minevegascasino:block/derby_gate";
    }

    static String derbySignKey(int level) {
        return "minevegascasino:block/derby_sign_" + Math.floorMod(level, 4);
    }

    // ------------------------------------------------------------------ 轮盘赌桌

    /** 桌子 2x2 块（part 0..3）。 */
    static String rouletteBodyKey(int part) {
        return "roulettecasino:block/roulette_body_" + Math.floorMod(part, 4);
    }

    static String rouletteRotorKey() {
        return "minevegascasino:block/roulette_rotor";
    }

    static String rouletteBallKey() {
        return "minevegascasino:block/roulette_ball";
    }

    /** 第 part 块桌子相对锚点方块的格偏移（2x2，锚点是其中一块）。 */
    static Vector3f rouletteCell(int part) {
        return new Vector3f(part & 1, 0, part >> 1);
    }

    /** 转盘圆心：锚点方块最小角起算 (16, 16) px。 */
    static final double ROULETTE_CENTRE = 16.0;

    // ------------------------------------------------------------------ 21 点桌

    /** 桌子 4x2 块（part 0..7，part 4 是锚点）。 */
    static String blackjackBodyKey(int part) {
        return "roulettecasino:block/blackjack_" + Math.floorMod(part, 8);
    }

    /** 一张牌：{@code -1} = 牌背，0..51 = 花色 * 13 + 点数。 */
    static String blackjackCardKey(int card) {
        return card < 0 ? "minevegascasino:block/bj_card_back" : "minevegascasino:block/bj_card_" + card;
    }

    /** 第 part 块桌子相对锚点方块的格偏移（4 列 x 2 行，锚点是第 2 列靠前那块）。 */
    static Vector3f blackjackCell(int part) {
        return new Vector3f((part % 4) - 1, 0, part / 4);
    }

    /** 桌面坐标（x 0..64、z 0..32，锚点在 x 16..32 / z 0..16）→ 相对锚点方块的偏移。 */
    static Vector3f bjPoint(double x, double y, double z) {
        return point(x - 16.0, y, z);
    }

    // ------------------------------------------------------------------ 扑克桌

    /** 桌子 4x3 块（part 0..11，part 5 是锚点）。 */
    static String pokerBodyKey(int part) {
        return "roulettecasino:block/poker_" + Math.floorMod(part, 12);
    }

    /** 第 part 块桌子相对锚点方块的格偏移（4 列 x 3 行，锚点是第 2 列中间那块）。 */
    static Vector3f pokerCell(int part) {
        return new Vector3f((part % 4) - 1, 0, (part / 4) - 1);
    }

    /** 桌面坐标（x 0..64、z 0..40，锚点在 x 16..32 / z 16..32）→ 相对锚点方块的偏移。 */
    static Vector3f pokerPoint(double x, double y, double z) {
        return point(x - 16.0, y, z - 16.0);
    }

    /**
     * 扑克牌：和 21 点同一套牌模型，但要横放 90°（所有牌都是 {@code -Math.PI / 2}）。
     */
    static Transformation pokerCard(int turns, Vector3f pivot, float scale) {
        Quaternionf rf = facing(turns);
        Vector3f t = rf.transform(new Vector3f(pivot), new Vector3f());
        Quaternionf local = new Quaternionf().rotationY((float) (-Math.PI / 2.0));
        return new Transformation(t, new Quaternionf(rf).mul(local).mul(R180),
                new Vector3f(scale, 1.0f, scale), new Quaternionf());
    }

    /**
     * 一张牌的变换。牌的模型自带朝向（牌面文字朝 -Z），{@code local} 取单位旋转就是
     * 「牌对着玩家」；厚度不随缩放走，所以缩放只作用在 x/z 上。
     */
    static Transformation card(int turns, Vector3f pivot, float scale) {
        Quaternionf rf = facing(turns);
        Vector3f t = rf.transform(new Vector3f(pivot), new Vector3f());
        return new Transformation(t, new Quaternionf(rf).mul(R180),
                new Vector3f(scale, 1.0f, scale), new Quaternionf());
    }

    // ------------------------------------------------------------------ 弹珠机

    /** 9 块外壳（3x3，part 4 是锚点）。 */
    static String plinkoBodyKey(int part) {
        return "roulettecasino:block/plinko_" + part;
    }

    static String plinkoBallKey() {
        return "minevegascasino:block/plinko_ball";
    }

    /** 口袋高亮框：亮 / 暗两档（只换自发光模型，位置不动）。 */
    static String plinkoRimKey(boolean lit) {
        return "minevegascasino:block/plinko_rim_" + (lit ? "on" : "off");
    }

    /**
     * 弹珠板坐标（x 0..48 左→右、y 0..48 下→上、球在 z=12）→ 相对锚点方块的偏移。
     * 板中心 (24,24) 正好落在锚点方块中心，所以两轴都减 16。
     */
    static Vector3f plinkoPoint(double x, double y, double z) {
        return point(x - 16.0, y - 16.0, z);
    }

    /** 弹珠第 part 块外壳相对锚点方块的格偏移（3 列 x 3 层，锚点是中间层）。 */
    static Vector3f plinkoCell(int part) {
        return new Vector3f((part % 3) - 1, (part / 3) - 1, 0);
    }

    /**
     * 鸭子赛跑的机器坐标（48x64 像素，锚点方块在 x[16..32] z[48..64]）→
     * 相对锚点方块底面中心的偏移。
     */
    static Vector3f dpoint(double px, double py, double pz) {
        return point(px - 16.0, py, pz - 48.0);
    }

    /** 轮盘第 part 块外壳相对锚点方块的格偏移（3 列 x 3 行，锚点是中间行）。 */
    static Vector3f wheelCell(int part) {
        return new Vector3f((part % 3) - 1, (part / 3) - 1, 0);
    }

    /** 鸭子第 part 块外壳相对锚点方块的格偏移（3 列 x 4 行，锚点是最靠前一行）。 */
    static Vector3f derbyCell(int part) {
        return new Vector3f((part % 3) - 1, 0, (part / 3) - 3);
    }


    static double drumCentreX(int reel) {
        return DRUM_X0[reel] + DRUM_WIDTH / 2.0;
    }

    /** 机器朝向（Bukkit yaw）折成 0..3 个 90° 档。 */
    static int turns(float yaw) {
        return Math.floorMod(Math.round(yaw / 90.0f), 4);
    }

    /** 把模型正面（+Z）转到机器的实际朝向。 */
    static Quaternionf facing(int turns) {
        return new Quaternionf().rotationY((float) (-turns * Math.PI / 2.0));
    }

    /** 机器本地坐标（px，正面朝 +Z）→ 相对实体原点的方块偏移。 */
    static Vector3f point(double px, double py, double pz) {
        return new Vector3f((float) ((px - 8.0) / 16.0), (float) (py / 16.0), (float) ((pz - 8.0) / 16.0));
    }

    /** 一个部件的变换：平移到 pivot、朝向朝 facing、自身再绕本地轴转 local。 */
    static Transformation part(int turns, Vector3f pivot, Quaternionf local, float scale) {
        Quaternionf rf = facing(turns);
        Vector3f t = rf.transform(new Vector3f(pivot), new Vector3f());
        Quaternionf left = new Quaternionf(rf).mul(local).mul(R180);
        return new Transformation(t, left, new Vector3f(scale, scale, scale), new Quaternionf());
    }

    static Transformation part(int turns, Vector3f pivot) {
        return part(turns, pivot, new Quaternionf(), 1.0f);
    }
}
