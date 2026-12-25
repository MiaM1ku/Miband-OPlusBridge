// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import java.lang.reflect.Modifier;

/**
 * OPPO Health is shrunk by R8, so its short class and member names move with every release.
 * An old short name often still exists in a newer build and means something else: on 6.13.3
 * {@code lq.e}, {@code dr.c}, {@code nt.a}, {@code kd.a} and the controller's {@code L()} are all
 * unrelated code. "First name that loads" is therefore unsafe between two shrunk builds.
 * The build is recognised once per class loader, and each hook takes its names from one table.
 * Unshrunk names (6.9.x) stay in the hooks and are still tried first.
 */
final class HostNames {
    /** Which release the table was read from. */
    final String build;

    // Device tab
    String eventType, eventListRefresh, resetSelection, deviceRow, deviceConstants, deviceTable;
    String rowApi;
    String[] rowBases;

    // Device manager
    String deviceManager, allRole, activeMacByRole, activeInfoByRole, primaryInfo, deviceBattery;
    String managerImpl, managerRemoveBond;
    String bluetoothUtil, bluetoothUtilDelete, managerAbility, managerAbilityDelete;
    String localDevices, localDevicesDelete, localDevicesSave;
    String deviceInfoAbility;
    String[] deviceRoleChecks;
    String[] fluidAbilities;
    String fluidCheck;
    String accountHelper, accountHelperGet;

    // Notifications
    String registerCenter, centerPosted, centerRemoved, centerService;
    String eventManager, managerPosted, managerRemoved, managerIntercept, interceptCheck;
    String interceptWorker, interceptSend;
    String roomHolder, roomStatus, roomQueryAll, roomSendSwitch;
    String[] roomWrites;
    String listenerUtil, listenerEnabled, listenerRun, listenerStop;
    String notificationRow, rowBind, rowRightLabel;
    String notifyActivityFragment, notifyFragmentScreen;
    String syncFragmentScreen, syncFragmentModel, syncModelData;
    String appContextHolder, appContextField;
    String toast, toastShow;

    // Device details panel
    String imageBean, watchFaceBean, panelData, panelAction, panelRows;

    // Find phone, weather, music
    String ringHandler, ringPlay, ringUtil, ringStop, findRow, rowClick;
    String weatherCloud, weatherFetch;
    String musicPresenter, musicClose, musicTotal, musicManager, musicService, musicNoControllers,
            musicSendTotal, musicHandler, musicHandle, musicAdjustVolume, musicRegister;

    // Home cards and sleep
    String cardBase, cardBind, cardRefresh, cardRefreshView;
    String dateUtils, sleepStart, sleepEnd, dayStart;
    String sleepLoad, sleepDayCard, sleepDayFragmentLoad, sleepDayLastRefresh;

    // Database service
    String statFactory, statGet, statDao, statDaoQuery, businessDelegate, commonDelegate;
    String refreshBroadcast, refreshBroadcastSend;
    String dataStore, dataStoreDelete;

    private HostNames(String build) {
        this.build = build;
    }

    private static volatile ClassLoader resolvedLoader;
    private static volatile HostNames resolved;

    static HostNames of(ClassLoader loader) {
        HostNames known = resolved;
        if (known != null && resolvedLoader == loader) return known;
        HostNames names = detect(loader);
        resolved = names;
        resolvedLoader = loader;
        return names;
    }

    static HostNames detect(ClassLoader loader) {
        return detect((type, field) -> hasStatic(loader, type, field));
    }

    /** The device manager facade keeps the unshrunk field {@code managerApi}, and its own name tells the build. */
    static HostNames detect(java.util.function.BiPredicate<String, String> hasStaticField) {
        for (HostNames names : new HostNames[] {v6133(), v6117()}) {
            if (hasStaticField.test(names.deviceManager, "managerApi")) return names;
        }
        return v6117();
    }

    private static boolean hasStatic(ClassLoader loader, String type, String field) {
        try {
            return Modifier.isStatic(Class.forName(type, false, loader).getDeclaredField(field).getModifiers());
        } catch (ClassNotFoundException | NoSuchFieldException | LinkageError missing) {
            return false;
        }
    }

    /** 6.11.7 and 6.11.11. */
    static HostNames v6117() {
        HostNames n = new HostNames("6.11.7");
        n.eventType = "lq.e";
        n.eventListRefresh = "lq.c";
        n.resetSelection = "L";
        n.deviceRow = "dr.c";
        n.deviceConstants = "ms.a0";
        n.deviceTable = "ms.d";
        n.rowApi = "iq.h";
        n.rowBases = new String[] {"lr.b", "lr.c", "lr.a", "gr.c"};

        n.deviceManager = "et.n";
        n.allRole = "nt.a";
        n.activeMacByRole = "u";
        n.activeInfoByRole = "r";
        n.primaryInfo = "h";
        n.deviceBattery = "g";
        n.managerImpl = "com.heytap.health.devicemanager.client.impl.d";
        n.managerRemoveBond = "B";
        n.bluetoothUtil = "com.heytap.health.devicemanager.util.m";
        n.bluetoothUtilDelete = "c";
        n.managerAbility = "com.heytap.health.devicemanager.util.o";
        n.managerAbilityDelete = "b";
        n.localDevices = "com.heytap.health.devicemanagerimpl.processor.o";
        n.localDevicesDelete = "c";
        n.localDevicesSave = "h";
        n.deviceInfoAbility = "com.heytap.health.devicemanager.deviceability.f";
        n.deviceRoleChecks = new String[] {"a3", "c3"};
        n.fluidAbilities = new String[] {"ys.h1", "ys.f1"};
        n.fluidCheck = "n3";
        n.accountHelper = "com.heytap.health.wallet.utils.j";
        n.accountHelperGet = "o";

        n.registerCenter = "com.heytap.health.watch.notification.d0";
        n.centerPosted = "d";
        n.centerRemoved = "h";
        n.centerService = "c";
        n.eventManager = "gg0.m";
        n.managerPosted = "d";
        n.managerRemoved = "h";
        n.managerIntercept = "b";
        n.interceptCheck = "a";
        n.interceptWorker = "gg0.b";
        n.interceptSend = "a";
        n.roomHolder = "jg0.k";
        n.roomStatus = "d";
        n.roomQueryAll = "i";
        n.roomSendSwitch = "j";
        n.roomWrites = new String[] {"a", "e", "f", "l"};
        n.listenerUtil = "com.heytap.health.watch.notification.w0";
        n.listenerEnabled = "b";
        n.listenerRun = "f";
        n.listenerStop = "g";
        n.notificationRow = "com.heytap.health.device.tab.itemview.wearable.l0";
        n.rowBind = "j";
        n.rowRightLabel = "H";
        n.notifyActivityFragment = "d6";
        n.notifyFragmentScreen = "f0";
        n.syncFragmentScreen = "f0";
        n.syncFragmentModel = "Y";
        n.syncModelData = "B";
        n.appContextHolder = "com.heytap.sports.record.details.running.p";
        n.appContextField = "a";
        n.toast = "com.heytap.health.base.app.y";
        n.toastShow = "b";

        n.imageBean = "jz.a0";
        n.watchFaceBean = "jz.b0";
        n.panelData = "u";
        n.panelAction = "b6";
        n.panelRows = "k6";

        n.ringHandler = "com.heytap.health.watch.commonsync.messagehandler.g";
        n.ringPlay = "a";
        n.ringUtil = "ne0.d";
        n.ringStop = "d";
        n.findRow = "com.heytap.health.device.tab.itemview.wearable.f0";
        n.rowClick = "J";
        n.weatherCloud = "com.heytap.weather.service.h";
        n.weatherFetch = "f";
        n.musicPresenter = "com.heytap.health.watch.music.control.z";
        n.musicClose = "i";
        n.musicTotal = "g";
        n.musicManager = "com.heytap.health.watch.music.control.r";
        n.musicService = "com.heytap.health.watch.music.control.w";
        n.musicNoControllers = "c";
        n.musicSendTotal = "g";
        n.musicHandler = "ay1.d";
        n.musicHandle = "a";
        n.musicAdjustVolume = "j";
        n.musicRegister = "k";

        n.cardBase = "mz.c";
        n.cardBind = "k";
        n.cardRefresh = "o";
        n.cardRefreshView = "r";
        n.dateUtils = "com.heytap.health.healthbase.util.e";
        n.sleepStart = "m";
        n.sleepEnd = "l";
        n.dayStart = "c";
        n.sleepLoad = "l60.c";
        n.sleepDayCard = "j60.a0";
        n.sleepDayFragmentLoad = "f0";
        n.sleepDayLastRefresh = "N";

        n.statFactory = "com.heytap.databaseengineservice.store.l";
        n.statGet = "b";
        n.statDao = "lb.o1";
        n.statDaoQuery = "i";
        n.businessDelegate = "kd.a";
        n.commonDelegate = "kd.c";
        n.refreshBroadcast = "kl1.i";
        n.refreshBroadcastSend = "m";
        n.dataStore = "com.heytap.databaseengineservice.store.j";
        n.dataStoreDelete = "a";
        return n;
    }

    /** 6.13.3 (6130300). */
    static HostNames v6133() {
        HostNames n = new HostNames("6.13.3");
        n.eventType = "tm.e";
        n.eventListRefresh = "tm.a";
        n.resetSelection = "M";
        n.deviceRow = "ln.c";
        n.deviceConstants = "vo.z";
        n.deviceTable = "vo.c";
        n.rowApi = "qm.g";
        n.rowBases = new String[] {"tn.b", "tn.c", "com.heytap.health.device.tab.itemview.wearable.a", "on.b"};

        n.deviceManager = "np.k";
        n.allRole = "vp.a";
        n.activeMacByRole = "d";
        n.activeInfoByRole = "n";
        n.primaryInfo = "h";
        n.deviceBattery = "g";
        n.managerImpl = "com.heytap.health.devicemanager.client.impl.c";
        n.managerRemoveBond = "A";
        n.bluetoothUtil = "com.heytap.health.devicemanager.util.k";
        n.bluetoothUtilDelete = "c";
        n.managerAbility = "com.heytap.health.devicemanager.util.m";
        n.managerAbilityDelete = "b";
        n.localDevices = "com.heytap.health.devicemanagerimpl.processor.m";
        n.localDevicesDelete = "c";
        n.localDevicesSave = "h";
        n.deviceInfoAbility = "com.heytap.health.devicemanager.deviceability.e";
        n.deviceRoleChecks = new String[] {"a3", "c3"};
        n.fluidAbilities = new String[] {"hp.i1", "hp.g1"};
        n.fluidCheck = "n3";
        n.accountHelper = "qg.a";
        n.accountHelperGet = "h";

        n.registerCenter = "com.heytap.health.watch.notification.d0";
        n.centerPosted = "onNotificationPosted";
        n.centerRemoved = "onNotificationRemoved";
        n.centerService = "c";
        n.eventManager = "sc0.m";
        n.managerPosted = "onNotificationPosted";
        n.managerRemoved = "onNotificationRemoved";
        n.managerIntercept = "b";
        n.interceptCheck = "a";
        n.interceptWorker = "sc0.b";
        n.interceptSend = "a";
        n.roomHolder = "vc0.k";
        n.roomStatus = "d";
        n.roomQueryAll = "i";
        n.roomSendSwitch = "j";
        n.roomWrites = new String[] {"a", "e", "f", "l"};
        n.listenerUtil = "com.heytap.health.watch.notification.y0";
        n.listenerEnabled = "b";
        n.listenerRun = "f";
        n.listenerStop = "g";
        n.notificationRow = "com.heytap.health.device.tab.itemview.wearable.l0";
        n.rowBind = "j";
        n.rowRightLabel = "H";
        n.notifyActivityFragment = "l6";
        n.notifyFragmentScreen = "b0";
        n.syncFragmentScreen = "b0";
        n.syncFragmentModel = "U";
        n.syncModelData = "y";
        n.appContextHolder = "com.heytap.health.base.base.n";
        n.appContextField = "a";
        n.toast = "com.heytap.health.base.app.y";
        n.toastShow = "b";

        n.imageBean = "sv.z";
        n.watchFaceBean = "sv.a0";
        n.panelData = "s";
        n.panelAction = "j6";
        n.panelRows = "s6";

        n.ringHandler = "com.heytap.health.watch.commonsync.messagehandler.g";
        n.ringPlay = "a";
        n.ringUtil = "za0.d";
        n.ringStop = "d";
        n.findRow = "com.heytap.health.device.tab.itemview.wearable.f0";
        n.rowClick = "J";
        n.weatherCloud = "com.heytap.weather.service.f";
        n.weatherFetch = "f";
        n.musicPresenter = "com.heytap.health.watch.music.control.a0";
        n.musicClose = "i";
        n.musicTotal = "g";
        n.musicManager = "com.heytap.health.watch.music.control.s";
        n.musicService = "com.heytap.health.watch.music.control.x";
        n.musicNoControllers = "c";
        n.musicSendTotal = "g";
        n.musicHandler = "a11.a";
        n.musicHandle = "a";
        n.musicAdjustVolume = "a";
        n.musicRegister = "b";

        n.cardBase = "vv.e";
        n.cardBind = "l";
        n.cardRefresh = "r";
        n.cardRefreshView = "u";
        n.dateUtils = "com.heytap.health.healthbase.util.c";
        n.sleepStart = "m";
        n.sleepEnd = "l";
        n.dayStart = "c";
        n.sleepLoad = "u20.c";
        n.sleepDayCard = "s20.z";
        n.sleepDayFragmentLoad = "c0";
        n.sleepDayLastRefresh = "O";

        n.statFactory = "com.heytap.databaseengineservice.store.m";
        n.statGet = "b";
        n.statDao = "s9.q1";
        n.statDaoQuery = "i";
        n.businessDelegate = "ra.a";
        n.commonDelegate = "ra.c";
        n.refreshBroadcast = "hg1.a";
        n.refreshBroadcastSend = "q";
        n.dataStore = "com.heytap.databaseengineservice.store.k";
        n.dataStoreDelete = "a";
        return n;
    }
}
