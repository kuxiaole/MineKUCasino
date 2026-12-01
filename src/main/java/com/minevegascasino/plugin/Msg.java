package com.minevegascasino.plugin;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;

/** 文案工具：统一走 &amp; 颜色码，和服务器其它自研插件保持一致。 */
public final class Msg {

    private final String prefix;

    public Msg(String prefix) {
        this.prefix = prefix == null ? "" : prefix;
    }

    public static String c(String s) {
        return s == null ? "" : ChatColor.translateAlternateColorCodes('&', s);
    }

    public String prefixed(String s) {
        return c(prefix) + c(s);
    }

    public void send(CommandSender to, String msg) {
        if (to == null || msg == null || msg.isEmpty()) {
            return;
        }
        to.sendMessage(prefixed(msg));
    }

    public void raw(CommandSender to, String msg) {
        if (to == null || msg == null || msg.isEmpty()) {
            return;
        }
        to.sendMessage(c(msg));
    }

    /** 占位符替换，只支持 {key} 形式，够用且不会误伤。 */
    public static String fill(String template, String... kv) {
        if (template == null) {
            return "";
        }
        String out = template;
        for (int i = 0; i + 1 < kv.length; i += 2) {
            out = out.replace("{" + kv[i] + "}", kv[i + 1] == null ? "" : kv[i + 1]);
        }
        return out;
    }
}
