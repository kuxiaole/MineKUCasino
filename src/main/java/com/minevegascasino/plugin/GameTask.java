package com.minevegascasino.plugin;

import java.util.UUID;

/**
 * 一次正在进行的游戏（老虎机的摇奖、轮盘的转动、鸭子的赛跑）。
 *
 * <p>插件关闭 / 重载时要能逐把退款，所以统一成这个接口——不管是哪台机器。</p>
 */
public interface GameTask {

    Machine machine();

    UUID playerId();

    /** 中断并退款。必须幂等。 */
    void abort();
}
