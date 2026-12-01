package com.minevegascasino.plugin;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Vault 经济薄封装。
 *
 * <p>所有扣款/发放都走 Vault，而不直接绑定某一个经济插件的 API。</p>
 */
public final class Eco {

    private final Economy econ;

    private Eco(Economy econ) {
        this.econ = econ;
    }

    /** 拿不到经济服务就返回 null，由主类决定禁用插件（不静默吞钱）。 */
    public static Eco hook() {
        try {
            RegisteredServiceProvider<Economy> rsp =
                    Bukkit.getServicesManager().getRegistration(Economy.class);
            if (rsp == null || rsp.getProvider() == null) {
                return null;
            }
            return new Eco(rsp.getProvider());
        } catch (Throwable t) {
            return null;
        }
    }

    public String providerName() {
        return econ.getName();
    }

    public double balance(OfflinePlayer player) {
        try {
            return econ.getBalance(player);
        } catch (Throwable t) {
            return 0.0;
        }
    }

    public boolean has(OfflinePlayer player, double amount) {
        return balance(player) >= amount - 1e-9;
    }

    /** 扣款。返回 false 表示没扣成功（余额不足 / 经济插件报错），调用方必须中止。 */
    public boolean take(OfflinePlayer player, double amount) {
        try {
            EconomyResponse r = econ.withdrawPlayer(player, amount);
            return r != null && r.transactionSuccess();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 发奖。返回 false 表示发放失败 —— 这种情况必须记日志，不能悄悄吞掉。 */
    public boolean give(OfflinePlayer player, double amount) {
        if (amount <= 0) {
            return true;
        }
        try {
            EconomyResponse r = econ.depositPlayer(player, amount);
            return r != null && r.transactionSuccess();
        } catch (Throwable t) {
            return false;
        }
    }

    public String format(double amount) {
        try {
            return econ.format(amount);
        } catch (Throwable t) {
            return String.valueOf(Math.round(amount * 100) / 100.0);
        }
    }
}
