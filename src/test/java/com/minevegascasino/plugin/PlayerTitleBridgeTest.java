package com.minevegascasino.plugin;

import cn.handyplus.title.api.param.TitleListParam;
import cn.handyplus.title.api.param.TitleRequireParam;
import cn.handyplus.title.constants.BuyTypeEnum;
import cn.handyplus.title.constants.TitlePositionEnum;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlayerTitleBridgeTest {
    private static final UUID PLAYER = UUID.fromString("4ef266ed-26a6-4385-b51f-6677a10ca00a");
    private static final int GOD = 10;
    private static final int GAMBLER = 20;

    @Test
    void titleCreationExplicitlySetsPositionLifetimeAndDefaultBrackets() {
        TitleListParam param = PlayerTitleBridge.titleParam("§6§l赌神", "全玩法累计净赚");
        assertEquals(TitlePositionEnum.ALL, param.getPosition());
        assertTrue(param.getPosition().canShow());
        assertEquals(0, param.getDay());
        assertEquals(0, param.getIsHide());
        assertEquals(Boolean.TRUE, param.getIsPrefixAndSuffix());
        assertEquals("§6§l赌神", param.getTitleName());
        assertNotNull(param.getRequires());
        assertNotNull(param.getBuffs());
    }

    @Test
    void titleCreationProvidesAnActivityRequirementForPlayerTitleInsert() {
        for (String title : new String[]{"§6§l赌神", "§c§l赌徒"}) {
            TitleListParam param = PlayerTitleBridge.titleParam(title, "全玩法达标奖励");
            assertEquals(1, param.getRequires().size());
            // PlayerTitle 5.5.6 的创建路径会直接读取第一项；此处必须可用。
            TitleRequireParam first = assertDoesNotThrow(() -> param.getRequires().get(0));
            assertEquals(BuyTypeEnum.ACTIVITY, first.getBuyType());
            assertEquals("activity", first.getBuyTypeName());
            assertEquals(0, first.getAmount());
            assertEquals("", first.getBuyData());
        }
    }

    @Test
    void thresholdBoundariesAndLargeNetValuesChooseTheCurrentTitle() {
        for (long net : new long[]{Long.MIN_VALUE, -100001, -100000, -99999, 0, 499999, 500000, 500001, Long.MAX_VALUE}) {
            FakeTitles api = new FakeTitles();
            PlayerTitleBridge.PlayerSync result = sync(api, net);
            assertTrue(result.success());
            assertEquals(net >= 500000, result.god().held(), "net=" + net);
            assertEquals(net <= -100000, result.gambler().held(), "net=" + net);
        }
    }

    @Test
    void awardsAreRevokedBelowTheThresholdAndCanBeEarnedAgain() {
        FakeTitles api = new FakeTitles();
        assertEquals(PlayerTitleBridge.TitleChange.GRANTED, sync(api, 500000).god().change());
        assertEquals(PlayerTitleBridge.TitleChange.REVOKED, sync(api, 499999).god().change());
        assertTrue(api.held.isEmpty());
        assertEquals(PlayerTitleBridge.TitleChange.GRANTED, sync(api, 500000).god().change());
        assertEquals(Set.of(GOD), api.held);

        sync(api, 0);
        assertEquals(PlayerTitleBridge.TitleChange.GRANTED, sync(api, -100000).gambler().change());
        assertEquals(PlayerTitleBridge.TitleChange.REVOKED, sync(api, -99999).gambler().change());
        assertTrue(api.held.isEmpty());
        assertEquals(PlayerTitleBridge.TitleChange.GRANTED, sync(api, -100000).gambler().change());
        assertEquals(Set.of(GAMBLER), api.held);
    }

    @Test
    void switchingTitlesRemovesThePreviousOneBeforeGrantingTheNext() {
        FakeTitles api = new FakeTitles();
        api.held.add(GAMBLER);
        assertTrue(sync(api, 600000).success());
        assertEquals(List.of("revoke:20", "grant:10"), api.actions);
        assertEquals(Set.of(GOD), api.held);

        api.actions.clear();
        assertTrue(sync(api, -200000).success());
        assertEquals(List.of("revoke:10", "grant:20"), api.actions);
        assertEquals(Set.of(GAMBLER), api.held);
    }

    @Test
    void oldPermanentRewardsAreReconciledWithoutTouchingOtherTitles() {
        FakeTitles api = new FakeTitles();
        api.held.addAll(Set.of(GOD, GAMBLER, 999));
        PlayerTitleBridge.PlayerSync result = sync(api, 0);
        assertTrue(result.success());
        assertFalse(result.god().held());
        assertFalse(result.gambler().held());
        assertEquals(Set.of(999), api.held);
    }

    @Test
    void failedRemovalKeepsOwnershipAndBlocksTheOppositeGrantUntilRetry() {
        FakeTitles api = new FakeTitles();
        api.held.add(GAMBLER);
        api.failRevoke = true;
        PlayerTitleBridge.PlayerSync failed = sync(api, 500000);
        assertFalse(failed.success());
        assertTrue(failed.gambler().held());
        assertFalse(failed.god().held());
        assertEquals(List.of("revoke:20"), api.actions);

        api.failRevoke = false;
        assertTrue(sync(api, 500000).success());
        assertEquals(Set.of(GOD), api.held);
    }

    @Test
    void failedGrantIsRetriedAndExistingOwnershipDoesNotCauseRepeatedApiWrites() {
        FakeTitles api = new FakeTitles();
        api.failGrant = true;
        PlayerTitleBridge.PlayerSync failed = sync(api, 500000);
        assertFalse(failed.success());
        assertFalse(failed.god().held());
        api.failGrant = false;
        assertEquals(PlayerTitleBridge.TitleChange.GRANTED, sync(api, 500000).god().change());
        api.actions.clear();
        assertEquals(PlayerTitleBridge.TitleChange.UNCHANGED, sync(api, 500000).god().change());
        assertTrue(api.actions.isEmpty());

        // Actual API ownership is authoritative even if a cached award flag used to be true.
        api.held.remove(GOD);
        assertEquals(PlayerTitleBridge.TitleChange.GRANTED, sync(api, 500000).god().change());
    }

    @Test
    void missingNameDoesNotPreventRemovalButAnAwardWaitsForAValidName() {
        FakeTitles api = new FakeTitles();
        api.held.add(GOD);
        PlayerTitleBridge.PlayerSync removed = PlayerTitleBridge.reconcileTitles(api, PLAYER, "", 0,
                500000, 100000, GOD, GAMBLER);
        assertTrue(removed.success());
        assertTrue(api.held.isEmpty());
        PlayerTitleBridge.PlayerSync pending = PlayerTitleBridge.reconcileTitles(api, PLAYER, null, 500000,
                500000, 100000, GOD, GAMBLER);
        assertFalse(pending.success());
        assertFalse(pending.god().held());
        assertTrue(sync(api, 500000).success());
    }

    @Test
    void stableEligibilitySkipsQueriesButBothThresholdCrossingsSyncImmediately() {
        FakeTitles api = new FakeTitles();
        PlayerTitleBridge.Entry entry = new PlayerTitleBridge.Entry();
        entry.net = 500000;
        refresh(api, entry, 1000L);
        assertEquals(2, api.queries);
        for (int round = 1; round <= 100; round++) {
            entry.net++;
            refresh(api, entry, 1000L + round);
        }
        assertEquals(2, api.queries, "100 unchanged settlements need no additional ownership reads");
        entry.net = 499999;
        refresh(api, entry, 1200L);
        assertEquals(4, api.queries);
        assertTrue(api.held.isEmpty());
        entry.net = -100000;
        refresh(api, entry, 1201L);
        assertEquals(6, api.queries);
        assertEquals(Set.of(GAMBLER), api.held);
    }

    @Test
    void expiredConfirmationRechecksExternalChangesOnTheNextSettlement() {
        FakeTitles api = new FakeTitles();
        PlayerTitleBridge.Entry entry = new PlayerTitleBridge.Entry();
        entry.net = 500000;
        refresh(api, entry, 1000L);
        api.held.remove(GOD);
        refresh(api, entry, 30999L);
        assertEquals(2, api.queries);
        refresh(api, entry, 31000L);
        assertEquals(4, api.queries);
        assertEquals(Set.of(GOD), api.held);
    }

    @Test
    void persistedAwardFlagsAlwaysRequireFreshOwnershipVerification() {
        PlayerTitleBridge.Entry entry = new PlayerTitleBridge.Entry();
        entry.net = 500000;
        entry.godAwarded = true;
        FakeTitles api = new FakeTitles();
        refresh(api, entry, 1000L);
        assertEquals(2, api.queries);
        assertEquals(Set.of(GOD), api.held);
    }

    @Test
    void aFailedSyncCannotCreateAValidConfirmation() {
        FakeTitles api = new FakeTitles();
        api.failGrant = true;
        PlayerTitleBridge.Entry entry = new PlayerTitleBridge.Entry();
        entry.net = 500000;
        refresh(api, entry, 1000L);
        assertEquals(0L, entry.verifiedUntil);
        assertTrue(entry.needsSync(500000, 100000, 1001L));
        api.failGrant = false;
        refresh(api, entry, 1001L);
        assertEquals(4, api.queries);
        assertEquals(Set.of(GOD), api.held);
    }

    @Test
    void settlementDuringAnInFlightGrantQueuesAnImmediateCorrection() {
        FakeTitles api = new FakeTitles();
        PlayerTitleBridge.Entry entry = new PlayerTitleBridge.Entry();
        entry.net = 500000;
        PlayerTitleBridge.PlayerSync inFlight = sync(api, entry.net);
        // A newer round settles before the async worker applies its old result.
        entry.net = 499999;
        entry.confirm(inFlight, 1000L);
        assertTrue(entry.needsSync(500000, 100000, 1000L));
        refresh(api, entry, 1000L);
        assertTrue(api.held.isEmpty());
        assertFalse(entry.needsSync(500000, 100000, 1001L));
    }

    @Test
    void yamlEncodingUsesAnIsolatedSnapshotAndPreservesTheExistingSchema() throws Exception {
        PlayerTitleBridge.Entry entry = new PlayerTitleBridge.Entry();
        entry.name = "玩家: 'KU'\n第二行";
        entry.net = 500000;
        entry.godAwarded = true;
        var saved = new PlayerTitleBridge.SaveSnapshot(GOD, GAMBLER, true,
                Map.of(PLAYER, entry.saved()), 7L);
        entry.name = "newer name";
        entry.net = -100000;
        entry.godAwarded = false;
        entry.gamblerAwarded = true;
        YamlConfiguration yml = new YamlConfiguration();
        yml.loadFromString(PlayerTitleBridge.encode(saved));
        String base = "players." + PLAYER;
        assertEquals(GOD, yml.getInt("titles.god"));
        assertEquals(GAMBLER, yml.getInt("titles.gambler"));
        assertTrue(yml.getBoolean("ledger-initialized"));
        assertEquals("玩家: 'KU'\n第二行", yml.getString(base + ".name"));
        assertEquals(500000L, yml.getLong(base + ".net"));
        assertTrue(yml.getBoolean(base + ".god-awarded"));
        assertFalse(yml.getBoolean(base + ".gambler-awarded"));
        assertEquals(Set.of("name", "net", "god-awarded", "gambler-awarded"),
                yml.getConfigurationSection(base).getKeys(false));
    }

    private static void refresh(FakeTitles api, PlayerTitleBridge.Entry entry, long now) {
        if (entry.needsSync(500000, 100000, now)) entry.confirm(sync(api, entry.net), now);
    }

    private static PlayerTitleBridge.PlayerSync sync(FakeTitles api, long net) {
        return PlayerTitleBridge.reconcileTitles(api, PLAYER, "Alex", net, 500000, 100000, GOD, GAMBLER);
    }

    private static final class FakeTitles implements PlayerTitleBridge.TitleAccess {
        final Set<Integer> held = new HashSet<>();
        final List<String> actions = new ArrayList<>();
        boolean failGrant;
        boolean failRevoke;
        int queries;

        @Override
        public boolean exists(UUID id, int titleId) {
            assertEquals(PLAYER, id);
            queries++;
            return held.contains(titleId);
        }

        @Override
        public boolean grant(String name, UUID id, int titleId) {
            assertEquals(PLAYER, id);
            assertEquals("Alex", name);
            actions.add("grant:" + titleId);
            return !failGrant && held.add(titleId);
        }

        @Override
        public boolean revoke(UUID id, int titleId) {
            assertEquals(PLAYER, id);
            actions.add("revoke:" + titleId);
            return !failRevoke && held.remove(titleId);
        }
    }
}
