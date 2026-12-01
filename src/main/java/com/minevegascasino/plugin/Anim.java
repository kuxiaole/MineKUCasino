package com.minevegascasino.plugin;

/**
 * 动画帧去重。
 *
 * <p>各个任务用「上一帧的值」判断这一帧要不要真的发包，省带宽。但上一帧的初始值如果是
 * {@link Double#NaN}（表示「还没发过」），直接写 {@code Math.abs(now - last) > eps}
 * 会得到 {@code NaN > eps} = {@code false} —— 于是<b>第一帧永远被判成「没变」，
 * 之后每一帧都拿 NaN 比，结果一次都不发，整台机器定死在出生姿态</b>。
 * 轮盘赌桌的转子和球就是这么冻住的。</p>
 *
 * <p>所以统一走这里：NaN 一律当作「变了」，比较也用同一种 NaN 语义。</p>
 */
final class Anim {

    /** 默认灵敏度：位置/角度变化超过千分之一才值得重发一帧。 */
    static final double EPS = 1.0e-3;

    private Anim() {
    }

    /** 这一帧的值跟上一帧比，值不值得发包（{@code last} 是 NaN 时一律发包）。 */
    static boolean moved(double now, double last) {
        return moved(now, last, EPS);
    }

    static boolean moved(double now, double last, double eps) {
        if (Double.isNaN(now)) {
            // 这一帧算不出有效值（除零、未初始化）：宁可不发，也绝不把 NaN 塞给实体变换
            return false;
        }
        return Double.isNaN(last) || Math.abs(now - last) > eps;
    }
}
